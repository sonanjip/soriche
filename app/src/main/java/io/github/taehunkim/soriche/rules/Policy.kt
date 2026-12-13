package io.github.taehunkim.soriche.rules

import java.text.Normalizer
import java.util.Locale

data class AppIdentity(val profile: Long, val pkg: String) {
    val key get() = "$profile:$pkg"
    companion object {
        fun parse(key: String) = AppIdentity(key.substringBefore(':').toLong(), key.substringAfter(':'))
    }
}

fun normalized(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()

/** Validates a short phrase or semantic condition, rejecting control characters and structural delimiters. */
internal fun validConditionText(text: String?, maxLength: Int): String? =
    text?.trim()?.takeIf {
        it.length in 2..maxLength && normalized(it).isNotEmpty() &&
            it.none { ch -> ch < ' ' || ch == '\u007f' || ch in "{}`" }
    }

data class Keyword(val id: String, val text: String, val apps: Set<AppIdentity>? = null, val enabled: Boolean = true) {
    val value get() = normalized(text)
    fun matches(app: AppIdentity, fields: List<String>) =
        enabled && value.isNotEmpty() && (apps == null || app in apps) && fields.any { value in normalized(it) }
}

enum class Action { KEEP, REMOVE, REMIND }
data class Category(val id: String, val name: String, val description: String, val action: Action = Action.KEEP)

/** Entailment score threshold for semantic [Rule.aiCondition] and [ClassificationRule.aiCondition] matching. */
const val AI_CONDITION_MIN_SCORE = 0.70f

data class ClassificationRule(
    val id: String,
    val app: AppIdentity?,
    val category: String,
    val learned: Boolean,
    val order: Int = 0,
    val pinned: Boolean = false,
    val channel: String? = null,
    val channelName: String? = null,
    val contains: String? = null,
    val aiCondition: String? = null,
    val model: String? = null,
    val evidenceCount: Int? = null,
    val learnedAt: Long? = null,
) {
    val scopeKey get() = "classify:${app?.key.orEmpty()}/${channel.orEmpty()}/${contains?.let(::normalized).orEmpty()}/${aiCondition?.let(::normalized).orEmpty()}"
    val specificity get() = (if (contains != null) 4 else 0) + (if (aiCondition != null) 3 else 0) +
        (if (channel != null) 2 else 0) + (if (app != null) 1 else 0)

    fun hasCondition(): Boolean = channel != null || !contains.isNullOrBlank() || !aiCondition.isNullOrBlank()

    fun matchesDeterministic(identity: AppIdentity, channelId: String?, fields: List<String>): Boolean =
        hasCondition() &&
            (app == null || app == identity) &&
            (channel == null || channel == channelId) &&
            (contains == null || Keyword(id, contains).matches(identity, fields))

    fun matches(
        identity: AppIdentity,
        channelId: String?,
        fields: List<String>,
        matchedAiConditions: Set<String> = emptySet(),
    ): Boolean = matchesDeterministic(identity, channelId, fields) &&
        (aiCondition == null || normalized(aiCondition) in matchedAiConditions)
}

fun resolveClassificationRule(
    app: AppIdentity,
    channelId: String?,
    fields: List<String>,
    rules: List<ClassificationRule>,
    validCategories: Set<String>,
    paused: Set<String>,
    model: String? = null,
    conditionScores: Map<String, Float> = emptyMap(),
): ClassificationRule? {
    val matchedAi = conditionScores.filterValues { it >= AI_CONDITION_MIN_SCORE }.keys
    return rules.asSequence()
        .filter { it.id !in paused && it.category in validCategories }
        .filter { !it.learned || it.aiCondition == null || (model != null && it.model == model) }
        .filter { it.matches(app, channelId, fields, matchedAi) }
        .sortedWith(
            compareBy<ClassificationRule> { it.learned }
                .thenByDescending { it.specificity }
                .thenByDescending { it.aiCondition?.let { cond -> conditionScores[normalized(cond)] } ?: 1f }
                .thenBy { it.order },
        )
        .firstOrNull()
}

data class Rule(
    val id: String, val app: AppIdentity?, val category: String?, val action: Action,
    val learned: Boolean, val order: Int, val pinned: Boolean = false, val contains: String? = null, val model: String? = null,
    val evidenceCount: Int? = null, val dismissedCount: Int? = null, val openedCount: Int? = null, val learnedAt: Long? = null,
    val channel: String? = null, val channelName: String? = null, val aiCondition: String? = null,
) {
    val isCategoryWide: Boolean get() = channel == null && contains == null && aiCondition == null
    val scopeKey get() = scopeKey(app?.key, category, channel, contains, aiCondition)
    val specificity get() = (if (contains != null) 4 else 0) + (if (aiCondition != null) 2 else 0) + (if (channel != null) 1 else 0)

    fun matchesDeterministic(identity: AppIdentity, categoryId: String?, fields: List<String>, channelId: String? = null) =
        (app == null || app == identity) &&
            (category == null || category == categoryId) &&
            (channel == null || channel == channelId) &&
            (contains == null || Keyword(id, contains).matches(identity, fields))

    fun matches(
        identity: AppIdentity,
        categoryId: String?,
        fields: List<String>,
        channelId: String? = null,
        matchedAiConditions: Set<String> = emptySet(),
    ) = matchesDeterministic(identity, categoryId, fields, channelId) &&
        (aiCondition == null || normalized(aiCondition) in matchedAiConditions)
}

internal fun scopeKey(
    identity: String?,
    category: String?,
    channel: String? = null,
    contains: String? = null,
    aiCondition: String? = null,
): String {
    val base = "${identity.orEmpty()}/${category.orEmpty()}"
    return if (channel == null && contains == null && aiCondition == null) base
    else "$base/${channel.orEmpty()}/${contains?.let(::normalized).orEmpty()}/${aiCondition?.let(::normalized).orEmpty()}"
}

data class Choice(val action: Action, val rule: String)
fun resolve(
    app: AppIdentity, category: String, fallback: Action, rules: List<Rule>, paused: Set<String>,
    fields: List<String> = emptyList(), model: String? = null,
    channelId: String? = null, matchedAiConditions: Set<String> = emptySet(),
): Choice {
    val id = "category:$category"
    if (id in paused) return Choice(Action.KEEP, id)
    val matches = rules.filter { it.matches(app, category, fields, channelId, matchedAiConditions) }
    val stopped = matches.firstOrNull { it.id in paused }
    if (stopped != null) return Choice(Action.KEEP, stopped.id)
    val selected = matches
        .filter { !it.learned || (it.model == model && model != null) }
        .sortedWith(
            compareBy<Rule> { it.learned }
                .thenByDescending { it.specificity }
                .thenBy { it.action != Action.KEEP }
                .thenBy { it.order },
        )
        .firstOrNull()
    if (selected != null) return Choice(selected.action, selected.id)
    return Choice(fallback, id)
}

/** Resolve a manual decision only when no AI condition is involved and every possible category gives the same result. */
internal fun categoryIndependentManualChoice(
    app: AppIdentity,
    categories: List<Category>,
    rules: List<Rule>,
    paused: Set<String>,
    fields: List<String>,
    channelId: String? = null,
): Choice? {
    val relevantManual = rules.filter { !it.learned || it.id in paused }
    // If any potentially matching rule depends on an AI condition, defer until idle AI evaluation runs.
    if (relevantManual.any { it.aiCondition != null && it.matchesDeterministic(app, it.category, fields, channelId) }) {
        return null
    }
    val possibilities = categories.map { category ->
        resolve(app, category.id, Action.KEEP, relevantManual, paused, fields, channelId = channelId)
    }
    val choice = possibilities.firstOrNull() ?: return null
    return choice.takeIf { it.rule.startsWith("category:").not() && possibilities.all { candidate -> candidate == it } }
}

/** Id of the built-in fallback category: never scored; uncertain notifications are filed under it and kept. */
const val OTHER_CATEGORY = "other"

/** Lowest top score that still picks a category; below it the classification is uncertain. */
const val MIN_SCORE = .50f

const val PERSONAL_CATEGORY = "personal"
const val GROUP_CATEGORY = "groups"

/**
 * The chat's own group flag settles personal versus group messages, which text alone rarely shows. It only swaps a
 * [best] guess of one messaging category for the other when that category exists: any other category, and an
 * uncertain result (null), stand, so an ad sent as a chat is not filed as a personal message.
 */
fun conversationCategory(best: String?, groupConversation: Boolean?, available: Set<String>): String? {
    val messaging = when (groupConversation) {
        true -> GROUP_CATEGORY
        false -> PERSONAL_CATEGORY
        null -> return best
    }.takeIf { it in available } ?: return best
    return if (best == PERSONAL_CATEGORY || best == GROUP_CATEGORY) messaging else best
}

/** True when a removal summary is due: [count] removals since [sinceMs], or [hours] passed with at least one. */
fun digestDue(pending: Int, sinceMs: Long, nowMs: Long, count: Int, hours: Int): Boolean =
    pending >= 1 && (pending >= count || nowMs - sinceMs >= hours * 3_600_000L)

/** Index of the highest score when it reaches [MIN_SCORE]; null when none does or any score is invalid. */
fun winner(scores: FloatArray): Int? {
    if (scores.isEmpty() || scores.any { !it.isFinite() || it !in 0f..1f }) return null
    return scores.indices.maxBy { scores[it] }.takeIf { scores[it] >= MIN_SCORE }
}

fun removalKind(reason: Int, requested: Boolean): String = when (reason) {
    1 -> "CLICK_REMOVED"
    2 -> "USER_DISMISSED"
    3 -> "USER_DISMISSED_ALL"
    8, 9 -> "SOURCE_CANCELLED"
    10 -> if (requested) "SELF_DISMISSED" else "OTHER_REMOVAL"
    12, 13 -> "GROUP_CHANGE"
    else -> "OTHER_REMOVAL"
}

internal fun mayExecute(expectedVersion: Long, version: Long, revisionCurrent: Boolean, archived: Boolean,
                        automatic: Boolean, managed: Boolean, protection: String?) =
    expectedVersion == version && revisionCurrent && archived && automatic && managed && protection == null

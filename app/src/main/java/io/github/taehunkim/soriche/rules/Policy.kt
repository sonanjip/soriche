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

data class Keyword(val id: String, val text: String, val apps: Set<AppIdentity>? = null, val enabled: Boolean = true) {
    val value get() = normalized(text)
    fun matches(app: AppIdentity, fields: List<String>) =
        enabled && value.isNotEmpty() && (apps == null || app in apps) && fields.any { value in normalized(it) }
}

enum class Action { KEEP, REMOVE, REMIND }
data class Category(val id: String, val name: String, val description: String, val action: Action = Action.KEEP)
data class Rule(
    val id: String, val app: AppIdentity?, val category: String?, val action: Action,
    val learned: Boolean, val order: Int, val pinned: Boolean = false, val contains: String? = null, val model: String? = null,
    val evidenceCount: Int? = null, val dismissedCount: Int? = null, val openedCount: Int? = null, val learnedAt: Long? = null,
) {
    val scopeKey get() = scopeKey(app?.key, category)

    fun matches(identity: AppIdentity, categoryId: String?, fields: List<String>) =
        (app == null || app == identity) && (category == null || category == categoryId) &&
            (contains == null || Keyword(id, contains).matches(identity, fields))
}

internal fun scopeKey(identity: String?, category: String?) = "${identity.orEmpty()}/${category.orEmpty()}"

data class Choice(val action: Action, val rule: String)
fun resolve(
    app: AppIdentity, category: String, fallback: Action, rules: List<Rule>, paused: Set<String>,
    fields: List<String> = emptyList(), model: String? = null,
): Choice {
    val id = "category:$category"
    if (id in paused) return Choice(Action.KEEP, id)
    val matches = rules.filter { it.matches(app, category, fields) }
    val stopped = matches.firstOrNull { it.id in paused }
    if (stopped != null) return Choice(Action.KEEP, stopped.id)
    val selected = matches.filter { !it.learned || it.model == model && model != null }.sortedWith(compareBy<Rule> { it.learned }.thenBy { it.action != Action.KEEP }.thenBy { it.order })
        .firstOrNull()
    if (selected != null) return Choice(selected.action, selected.id)
    return Choice(fallback, id)
}

/** Resolve a manual decision only when every possible category gives the same result. */
internal fun categoryIndependentManualChoice(
    app: AppIdentity, categories: List<Category>, rules: List<Rule>, paused: Set<String>, fields: List<String>,
): Choice? {
    val manual = rules.filter { !it.learned || it.id in paused }
    val possibilities = categories.map { category ->
        resolve(app, category.id, Action.KEEP, manual, paused, fields)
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

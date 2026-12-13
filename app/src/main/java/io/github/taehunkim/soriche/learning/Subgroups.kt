package io.github.taehunkim.soriche.learning

import io.github.taehunkim.soriche.archive.Sample
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.archive.conversationFields
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.rules.Keyword
import io.github.taehunkim.soriche.rules.normalized
import io.github.taehunkim.soriche.rules.validConditionText
import io.github.taehunkim.soriche.settings.objects
import org.json.JSONArray

internal data class SubgroupCandidate(
    val channel: String? = null,
    val channelName: String? = null,
    val contains: String? = null,
    val count: Int,
    val dismissed: Int,
    val opened: Int,
    val examples: List<Sample>,
)

internal data class ClassificationCandidate(
    val identity: String,
    val targetCategory: String,
    val channel: String? = null,
    val channelName: String? = null,
    val contains: String? = null,
    val matchingCorrections: List<Snapshot>,
)

private val bracketTagRegex = Regex("""[\[({\【\〔][^\]\)\}\】\〕]{1,20}[\]\)\}\】\〕]""")
private val prefixDelimiterRegex = Regex("""[:：·|\-]""")
private val whitespaceRegex = Regex("""\s+""")

/**
 * Extracts deterministic sub-cohorts (by notification channel or recurring title/sender phrase) when a
 * broader (app, category) cohort contains at least 20 matching independent observations with high consistency.
 */
internal fun extractSubgroups(samples: List<Sample>, maxPhraseCandidates: Int = 6): List<SubgroupCandidate> {
    val independent = samples
        .filter { it.kind in setOf("USER_DISMISSED", "CLICK_REMOVED") }
        .distinctBy(Sample::life)
    if (independent.size < 20) return emptyList()

    val results = mutableListOf<SubgroupCandidate>()

    // 1) Notification channel subgroups (strictly narrower than the whole group).
    independent.filter { !it.channel.isNullOrBlank() }
        .groupBy { it.channel!! }
        .forEach { (channelId, group) ->
            if (group.size >= 20 && group.size < independent.size && isConsistentCohort(group)) {
                val label = group.firstNotNullOfOrNull { it.channelName?.takeIf(String::isNotBlank) }
                results += SubgroupCandidate(
                    channel = channelId,
                    channelName = label,
                    count = group.size,
                    dismissed = group.count { it.kind == "USER_DISMISSED" },
                    opened = group.count { it.kind == "CLICK_REMOVED" },
                    examples = group.take(3),
                )
            }
        }

    // 2) Recurring phrase/tag/sender subgroups.
    val candidatePhrases = linkedMapOf<String, String>()
    independent.forEach { sample ->
        extractCandidatePhrases(sample.title, sample.body, sample.conversation).forEach { phrase ->
            val key = normalized(phrase)
            if (key.length >= 2 && key !in candidatePhrases) {
                candidatePhrases[key] = phrase
            }
        }
    }

    val phraseSubgroups = candidatePhrases.values.mapNotNull { phrase ->
        val kw = Keyword("sub", phrase)
        val matching = independent.filter { sample ->
            kw.matches(AppIdentity.parse(sample.identity), sample.searchableFields)
        }
        if (matching.size < 20 || matching.size >= independent.size || !isConsistentCohort(matching)) {
            null
        } else {
            SubgroupCandidate(
                contains = phrase,
                count = matching.size,
                dismissed = matching.count { it.kind == "USER_DISMISSED" },
                opened = matching.count { it.kind == "CLICK_REMOVED" },
                examples = matching.take(3),
            )
        }
    }.sortedWith(
        compareByDescending<SubgroupCandidate> { it.opened == 0 && it.dismissed * 10 >= it.count * 9 }
            .thenByDescending { it.count }
            .thenBy { it.contains?.length ?: Int.MAX_VALUE },
    ).take(maxPhraseCandidates)

    results += phraseSubgroups
    return results
}

private fun isConsistentCohort(group: List<Sample>): Boolean {
    val dismissed = group.count { it.kind == "USER_DISMISSED" }
    val opened = group.count { it.kind == "CLICK_REMOVED" }
    val cleanRemoval = !group.any { it.feedback } && opened == 0 && dismissed * 10 >= group.size * 9
    val strongOpen = opened * 10 >= group.size * 9
    return cleanRemoval || strongOpen
}

internal fun extractCandidatePhrases(title: String, body: String, conversationJson: String): List<String> = buildList {
    for (source in listOf(title, body.lineSequence().firstOrNull().orEmpty())) {
        bracketTagRegex.findAll(source).forEach { match ->
            validConditionText(match.value, 24)?.let(::add)
        }
    }
    if (title.isNotBlank()) {
        val prefix = title.split(prefixDelimiterRegex, limit = 2).firstOrNull()?.trim()
        if (prefix != null && prefix.length < title.trim().length) {
            validConditionText(prefix, 24)?.let(::add)
        }
        title.split(whitespaceRegex).forEach { rawToken ->
            val cleaned = rawToken.trim(',', '.', '!', '?', '"', '\'', '·')
            if (cleaned.any { !it.isDigit() }) {
                validConditionText(cleaned, 20)?.let(::add)
            }
        }
    }
    JSONArray(conversationJson).objects().forEach { msg ->
        validConditionText(msg.optString("sender"), 24)?.let(::add)
    }
    // Keep conversationFields referenced so senders/texts stay consistent across modules.
    if (isEmpty() && conversationJson != "[]") {
        conversationFields(conversationJson).firstOrNull()?.let { validConditionText(it.take(20), 20)?.let(::add) }
    }
}

/**
 * Finds deterministic (channel or recurring phrase) classification rule candidates backed by >= [minCount]
 * consistent user category corrections and 0 conflicting user corrections/feedback in [allAppSnapshots].
 */
internal fun extractDeterministicClassificationCandidates(
    identity: String,
    targetCategory: String,
    correctionsToTarget: List<Snapshot>,
    allAppSnapshots: List<Snapshot>,
    minCount: Int = 3,
): List<ClassificationCandidate> {
    val distinctCorrections = correctionsToTarget.distinctBy(Snapshot::life)
    if (distinctCorrections.size < minCount) return emptyList()
    val app = AppIdentity.parse(identity)
    val results = mutableListOf<ClassificationCandidate>()

    // 1) By notification channel.
    distinctCorrections.filter { !it.channel.isNullOrBlank() }
        .groupBy { it.channel!! }
        .forEach { (channelId, group) ->
            if (group.size >= minCount && !hasClassificationConflict(allAppSnapshots, targetCategory) { it.channel == channelId }) {
                results += ClassificationCandidate(
                    identity = identity,
                    targetCategory = targetCategory,
                    channel = channelId,
                    channelName = group.firstNotNullOfOrNull { it.channelName?.takeIf(String::isNotBlank) },
                    matchingCorrections = group,
                )
            }
        }

    // 2) By recurring phrase in title/sender.
    val phrases = linkedMapOf<String, String>()
    distinctCorrections.forEach { row ->
        extractCandidatePhrases(row.title, row.body, row.conversation).forEach { phrase ->
            val key = normalized(phrase)
            if (key.length >= 2 && key !in phrases) phrases[key] = phrase
        }
    }
    phrases.values.forEach { phrase ->
        val kw = Keyword("cls", phrase)
        val matching = distinctCorrections.filter { kw.matches(app, it.searchableFields) }
        if (matching.size >= minCount && !hasClassificationConflict(allAppSnapshots, targetCategory) { kw.matches(app, it.searchableFields) }) {
            results += ClassificationCandidate(
                identity = identity,
                targetCategory = targetCategory,
                contains = phrase,
                matchingCorrections = matching,
            )
        }
    }

    return results.sortedWith(
        compareByDescending<ClassificationCandidate> { it.matchingCorrections.size }
            .thenByDescending { it.channel != null }
            .thenBy { it.contains?.length ?: 0 },
    )
}

internal fun hasClassificationConflict(
    allAppSnapshots: List<Snapshot>,
    targetCategory: String,
    predicate: (Snapshot) -> Boolean,
): Boolean = allAppSnapshots.any { row ->
    predicate(row) && (
        row.feedback ||
            (row.correctedCategory != null && row.correctedCategory != targetCategory) ||
            (row.category == targetCategory && row.correctedCategory != null && row.correctedCategory != targetCategory)
        )
}

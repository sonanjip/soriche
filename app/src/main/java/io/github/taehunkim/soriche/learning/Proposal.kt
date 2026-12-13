package io.github.taehunkim.soriche.learning

import io.github.taehunkim.soriche.archive.Sample
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.rules.Action
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.rules.Keyword
import io.github.taehunkim.soriche.rules.validConditionText
import org.json.JSONObject

internal enum class ProposalKind { ACTION, CLASSIFY }

internal data class Proposal(
    val identity: String,
    val category: String,
    val action: Action,
    val count: Int,
    val kind: ProposalKind = ProposalKind.ACTION,
    val channel: String? = null,
    val contains: String? = null,
    val aiCondition: String? = null,
) {
    val hasSubScope: Boolean get() = channel != null || contains != null || aiCondition != null

    companion object {
        private val requiredActionFields = setOf("identity", "category", "action", "count", "reason")
        private val allowedActionFields = requiredActionFields + setOf("kind", "channel", "contains", "aiCondition")
        private val requiredClassifyFields = setOf("kind", "identity", "category", "count", "reason")
        private val allowedClassifyFields = requiredClassifyFields + setOf("channel", "contains", "aiCondition")

        /** Small chat models often wrap their JSON in one Markdown code fence; anything else around it is rejected. */
        private val fence = Regex("""\A\s*```(?:json)?[ \t]*\n(.*)\n[ \t]*```\s*\z""", RegexOption.DOT_MATCHES_ALL)

        private fun JSONObject.optionalScopeString(key: String, maxLength: Int, conditionCheck: Boolean): String? {
            if (!has(key) || isNull(key)) return null
            val value = get(key)
            check(value is String)
            val trimmed = value.trim()
            if (trimmed.isEmpty()) return null
            return if (conditionCheck) {
                checkNotNull(validConditionText(trimmed, maxLength))
            } else {
                check(trimmed.length <= maxLength && trimmed.none { it < ' ' || it == '\u007f' })
                trimmed
            }
        }

        fun parse(text: String): Proposal? = runCatching {
            val reader = org.json.JSONTokener(fence.matchEntire(text)?.groupValues?.get(1) ?: text)
            val obj = reader.nextValue() as JSONObject
            check(reader.nextClean() == '\u0000')
            val keys = obj.keys().asSequence().toSet()
            val rawKind = if (obj.has("kind") && !obj.isNull("kind")) obj.get("kind") as String else "action"
            val kind = when (rawKind.lowercase()) {
                "action" -> ProposalKind.ACTION
                "classify" -> ProposalKind.CLASSIFY
                else -> error("Unknown proposal kind")
            }
            if (kind == ProposalKind.ACTION) {
                check(keys.containsAll(requiredActionFields) && allowedActionFields.containsAll(keys))
            } else {
                check(keys.containsAll(requiredClassifyFields) && allowedClassifyFields.containsAll(keys))
            }
            val count = obj.get("count")
            check(count is Int && count >= 0)
            val reason = obj.get("reason")
            check(reason is String && reason.isNotBlank() && reason.length <= 240)
            val identity = obj.get("identity") as String
            AppIdentity.parse(identity)
            val category = (obj.get("category") as String).also { check(it.isNotBlank()) }
            val channel = obj.optionalScopeString("channel", 120, conditionCheck = false)
            val contains = obj.optionalScopeString("contains", 60, conditionCheck = true)
            val aiCondition = obj.optionalScopeString("aiCondition", 80, conditionCheck = true)
            if (kind == ProposalKind.CLASSIFY) {
                check(channel != null || contains != null || aiCondition != null)
            }
            val action = if (kind == ProposalKind.ACTION) Action.valueOf(obj.get("action") as String) else Action.KEEP
            Proposal(
                identity = identity,
                category = category,
                action = action,
                count = count,
                kind = kind,
                channel = channel,
                contains = contains,
                aiCondition = aiCondition,
            )
        }.getOrNull()
    }
}

internal fun Sample.matchesProposalScope(proposal: Proposal, aiMatchedLives: Set<String>? = null): Boolean {
    if (identity != proposal.identity || category != proposal.category) return false
    if (proposal.channel != null && channel != proposal.channel) return false
    if (proposal.contains != null && !Keyword("proposal", proposal.contains).matches(AppIdentity.parse(identity), searchableFields)) {
        return false
    }
    if (proposal.aiCondition != null && (aiMatchedLives == null || life !in aiMatchedLives)) return false
    return true
}

internal fun Snapshot.matchesProposalScope(
    proposal: Proposal,
    aiMatchedLives: Set<String>? = null,
    requireProposalCategory: Boolean = true,
): Boolean {
    if (identity != proposal.identity) return false
    if (requireProposalCategory && category != proposal.category) return false
    if (proposal.channel != null && channel != proposal.channel) return false
    if (proposal.contains != null && !Keyword("proposal", proposal.contains).matches(app, searchableFields)) {
        return false
    }
    if (proposal.aiCondition != null && (aiMatchedLives == null || life !in aiMatchedLives)) return false
    return true
}

internal fun validEvidence(
    proposal: Proposal,
    rows: List<Sample>,
    counterexample: Boolean,
    aiMatchedLives: Set<String>? = null,
): Boolean {
    if (proposal.kind != ProposalKind.ACTION) return false
    if (proposal.aiCondition != null && aiMatchedLives == null) return false
    val independent = rows.filter {
        it.matchesProposalScope(proposal, aiMatchedLives) &&
            it.kind in setOf("USER_DISMISSED", "CLICK_REMOVED")
    }.distinctBy(Sample::life)
    val exactCountMatches = proposal.aiCondition != null || independent.size == proposal.count
    if (!exactCountMatches || independent.size < 20) return false
    if (proposal.action != Action.REMOVE) return true
    val dismissed = independent.count { it.kind == "USER_DISMISSED" }
    return !counterexample && independent.none { it.feedback || it.kind == "CLICK_REMOVED" } &&
        dismissed * 10 >= independent.size * 9
}

internal fun validClassificationEvidence(
    proposal: Proposal,
    appSnapshots: List<Snapshot>,
    aiMatchedLives: Set<String>? = null,
    minCorrections: Int = 3,
): List<Snapshot>? {
    if (proposal.kind != ProposalKind.CLASSIFY || !proposal.hasSubScope) return null
    if (proposal.aiCondition != null && aiMatchedLives == null) return null
    val matching = appSnapshots.filter { it.matchesProposalScope(proposal, aiMatchedLives, requireProposalCategory = false) }
    val positive = matching.filter { it.correctedCategory == proposal.category }.distinctBy(Snapshot::life)
    if (positive.size < minCorrections) return null
    val hasConflict = hasClassificationConflict(matching, proposal.category) { true }
    if (hasConflict) return null
    return positive
}

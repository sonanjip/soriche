package io.github.taehunkim.soriche.learning

import io.github.taehunkim.soriche.archive.Sample
import io.github.taehunkim.soriche.rules.Action
import org.json.JSONObject

internal data class Proposal(val identity: String, val category: String, val action: Action, val count: Int) {
    companion object {
        private val fields = setOf("identity", "category", "action", "count", "reason")

        /** Small chat models often wrap their JSON in one Markdown code fence; anything else around it is rejected. */
        private val fence = Regex("""\A\s*```(?:json)?[ \t]*\n(.*)\n[ \t]*```\s*\z""", RegexOption.DOT_MATCHES_ALL)

        fun parse(text: String): Proposal? = runCatching {
            val reader = org.json.JSONTokener(fence.matchEntire(text)?.groupValues?.get(1) ?: text)
            val obj = reader.nextValue() as JSONObject
            check(reader.nextClean() == '\u0000' && obj.keys().asSequence().toSet() == fields)
            val count = obj.get("count")
            check(count is Int && count >= 0)
            val reason = obj.get("reason")
            check(reason is String && reason.isNotBlank() && reason.length <= 240)
            Proposal(obj.get("identity") as String, obj.get("category") as String, Action.valueOf(obj.get("action") as String), count)
        }.getOrNull()
    }
}

internal fun validEvidence(proposal: Proposal, rows: List<Sample>, counterexample: Boolean): Boolean {
    val independent = rows.filter { it.identity == proposal.identity && it.category == proposal.category &&
        it.kind in setOf("USER_DISMISSED", "CLICK_REMOVED") }
        .distinctBy(Sample::life)
    if (independent.size != proposal.count || independent.size < 20) return false
    if (proposal.action != Action.REMOVE) return true
    val dismissed = independent.count { it.kind == "USER_DISMISSED" }
    return !counterexample && independent.none { it.feedback || it.kind == "CLICK_REMOVED" } &&
        dismissed * 10 >= independent.size * 9
}

package io.github.taehunkim.soriche.learning

import io.github.taehunkim.soriche.rules.Action
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.settings.stringOrNull
import io.github.taehunkim.soriche.settings.strings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Validated evidence snapshot stored on [io.github.taehunkim.soriche.archive.RuleVersion.evidence].
 * Contains only verified counts and app identities — never prompt text or model-generated prose.
 */
internal data class VersionEvidence(
    val count: Int,
    val dismissed: Int,
    val opened: Int,
    val supporting: List<AppIdentity> = emptyList(),
) {
    fun toJson(): String = JSONObject()
        .put("count", count)
        .put("dismissed", dismissed)
        .put("opened", opened)
        .put("supporting", JSONArray(supporting.map(AppIdentity::key)))
        .toString()

    companion object {
        fun parse(raw: String?): VersionEvidence? = runCatching {
            val text = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
            val obj = JSONObject(text)
            val count = obj.getInt("count")
            val dismissed = obj.getInt("dismissed")
            val opened = obj.getInt("opened")
            check(count >= 0 && dismissed >= 0 && opened >= 0)
            val supporting = obj.optJSONArray("supporting")?.strings()?.map(AppIdentity::parse).orEmpty()
            VersionEvidence(count, dismissed, opened, supporting)
        }.getOrNull()
    }
}

internal enum class LearningOutcome {
    RULE_ADDED,
    RULE_UPDATED,
    RULE_MODEL_UPDATED,
    RULE_REMOVED_MATCHED_DEFAULT,
    CLASSIFICATION_ADDED,
    CLASSIFICATION_UPDATED,
    UNCHANGED,
    SUGGESTED,
}

internal data class DefaultOutcome(
    val category: String,
    val fromAction: Action,
    val toAction: Action,
    val applied: Boolean,
    val reverted: Boolean,
    val count: Int,
    val dismissed: Int,
    val opened: Int,
    val supporting: List<String>,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("category", category)
        .put("fromAction", fromAction.name)
        .put("toAction", toAction.name)
        .put("applied", applied)
        .put("reverted", reverted)
        .put("count", count)
        .put("dismissed", dismissed)
        .put("opened", opened)
        .put("supporting", JSONArray(supporting))

    companion object {
        fun fromJson(obj: JSONObject): DefaultOutcome {
            val count = obj.getInt("count")
            val dismissed = obj.getInt("dismissed")
            val opened = obj.getInt("opened")
            check(count >= 0 && dismissed >= 0 && opened >= 0)
            return DefaultOutcome(
                category = obj.getString("category"),
                fromAction = Action.valueOf(obj.getString("fromAction")),
                toAction = Action.valueOf(obj.getString("toAction")),
                applied = obj.getBoolean("applied"),
                reverted = obj.getBoolean("reverted"),
                count = count,
                dismissed = dismissed,
                opened = opened,
                supporting = obj.optJSONArray("supporting")?.strings().orEmpty(),
            )
        }
    }
}

/**
 * Structured summary of the latest learning run persisted in [io.github.taehunkim.soriche.archive.LearningRun.proposal].
 * Stores only validated identifiers, enum outcomes, validated scope conditions, and counts — never model prose.
 */
internal data class LearningSummary(
    val identity: String,
    val category: String,
    val action: Action,
    val outcome: LearningOutcome,
    val count: Int,
    val dismissed: Int? = null,
    val opened: Int? = null,
    val previousAction: Action? = null,
    val previousModel: String? = null,
    val model: String? = null,
    val defaultOutcome: DefaultOutcome? = null,
    val channel: String? = null,
    val channelName: String? = null,
    val contains: String? = null,
    val aiCondition: String? = null,
) {
    fun toJson(): String = JSONObject()
        .put("identity", identity)
        .put("category", category)
        .put("action", action.name)
        .put("outcome", outcome.name)
        .put("count", count)
        .put("dismissed", dismissed)
        .put("opened", opened)
        .put("previousAction", previousAction?.name)
        .put("previousModel", previousModel)
        .put("model", model)
        .put("defaultOutcome", defaultOutcome?.toJson())
        .put("channel", channel)
        .put("channelName", channelName)
        .put("contains", contains)
        .put("aiCondition", aiCondition)
        .toString()

    companion object {
        fun parse(raw: String?): LearningSummary? = runCatching {
            val text = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
            if (text.startsWith("{")) {
                val obj = JSONObject(text)
                val count = obj.getInt("count")
                check(count >= 0)
                val dismissed = if (obj.isNull("dismissed")) null else obj.getInt("dismissed").also { check(it >= 0) }
                val opened = if (obj.isNull("opened")) null else obj.getInt("opened").also { check(it >= 0) }
                val defaultObj = obj.optJSONObject("defaultOutcome")
                LearningSummary(
                    identity = obj.getString("identity"),
                    category = obj.getString("category"),
                    action = Action.valueOf(obj.getString("action")),
                    outcome = LearningOutcome.valueOf(obj.getString("outcome")),
                    count = count,
                    dismissed = dismissed,
                    opened = opened,
                    previousAction = obj.stringOrNull("previousAction")?.let(Action::valueOf),
                    previousModel = obj.stringOrNull("previousModel"),
                    model = obj.stringOrNull("model"),
                    defaultOutcome = defaultObj?.let(DefaultOutcome::fromJson),
                    channel = obj.stringOrNull("channel"),
                    channelName = obj.stringOrNull("channelName"),
                    contains = obj.stringOrNull("contains"),
                    aiCondition = obj.stringOrNull("aiCondition"),
                )
            } else {
                // Backward compatibility for legacy "identity / category / action / count" format.
                val fields = text.split(" / ")
                check(fields.size == 4)
                AppIdentity.parse(fields[0])
                val count = fields[3].toInt()
                check(count >= 0)
                LearningSummary(
                    identity = fields[0],
                    category = fields[1],
                    action = Action.valueOf(fields[2]),
                    outcome = LearningOutcome.SUGGESTED,
                    count = count,
                )
            }
        }.getOrNull()
    }
}

package io.github.taehunkim.soriche.settings

import io.github.taehunkim.soriche.rules.*
import org.json.JSONArray
import org.json.JSONObject

data class DefaultChange(
    val category: String, val action: Action, val previousAction: Action, val model: String,
    val managed: Set<AppIdentity>, val supporting: Set<AppIdentity>, val count: Int, val dismissed: Int, val opened: Int,
    val fromAction: Action = previousAction, val invalidated: Boolean = false,
)

data class Configuration(
    val version: Long = 0,
    val exceptionVersion: Long = 0,
    val automatic: Boolean = false,
    val collecting: Boolean = true,
    val learning: Boolean = true,
    val deferClassification: Boolean = false,
    val autoApplyDefaults: Boolean = false,
    val defaultChanges: List<DefaultChange> = emptyList(),
    val defaultProposals: List<DefaultChange> = emptyList(),
    val retentionDays: Int = 7,
    val managed: Set<AppIdentity> = emptySet(),
    val keywords: List<Keyword> = emptyList(),
    val categories: List<Category> = emptyList(),
    val classificationRules: List<ClassificationRule> = emptyList(),
    val rules: List<Rule> = emptyList(),
    val paused: Set<String> = emptySet(),
    val learningBlocked: Set<String> = emptySet(),
    /** Removal summary: post one when [digestCount] removals pile up or [digestHours] pass with at least one. */
    val digest: Boolean = true,
    val digestCount: Int = 10,
    val digestHours: Int = 6,
) {
    fun exception(identity: AppIdentity, fields: List<String>): String? =
        keywords.firstOrNull { it.matches(identity, fields) }?.let { "keyword:${it.id}" }

    fun defaultAction(category: Category, model: String): Action = defaultChanges.firstOrNull {
        it.category == category.id && !it.invalidated && it.model == model && it.managed == managed && it.previousAction == category.action
    }?.action ?: category.action

    fun json(): String = JSONObject()
        .put("version", version).put("exceptionVersion", exceptionVersion)
        .put("automatic", automatic).put("collecting", collecting).put("learning", learning)
        .put("deferClassification", deferClassification).put("autoApplyDefaults", autoApplyDefaults)
        .put("defaultChanges", JSONArray(defaultChanges.map(DefaultChange::json)))
        .put("defaultProposals", JSONArray(defaultProposals.map(DefaultChange::json)))
        .put("retention", retentionDays).put("managed", JSONArray(managed.map { it.key }))
        .put("apps", JSONArray())
        .put("keywords", JSONArray(keywords.map { kw ->
            JSONObject().put("id", kw.id).put("text", kw.text).put("normalized", kw.value)
                .put("enabled", kw.enabled).put("scope", kw.apps?.let { JSONArray(it.map(AppIdentity::key)) })
        }))
        .put("categories", JSONArray(categories.map {
            JSONObject().put("id", it.id).put("name", it.name).put("description", it.description).put("action", it.action.name)
        }))
        .put("classificationRules", JSONArray(classificationRules.map(ClassificationRule::json)))
        .put("rules", JSONArray(rules.map(Rule::json)))
        .put("paused", JSONArray(paused.toList())).put("learningBlocked", JSONArray(learningBlocked.toList()))
        .put("digest", digest).put("digestCount", digestCount).put("digestHours", digestHours).toString()

    companion object {
        fun read(value: String): Configuration {
            val obj = JSONObject(value)
            // Previously protected apps become unmanaged. Old archive entries keep their recorded reason.
            val formerExceptions = obj.optJSONArray("apps")?.objects().orEmpty()
                .filter { it.getBoolean("enabled") }.map { AppIdentity.parse(it.getString("app")) }.toSet()
            return Configuration(
                version = obj.getLong("version"),
                exceptionVersion = obj.getLong("exceptionVersion"),
                automatic = obj.getBoolean("automatic"),
                collecting = obj.getBoolean("collecting"),
                learning = obj.getBoolean("learning"),
                deferClassification = obj.optBoolean("deferClassification", false),
                autoApplyDefaults = obj.optBoolean("autoApplyDefaults", false),
                defaultChanges = obj.optJSONArray("defaultChanges")?.objects()?.map(::readDefaultChange).orEmpty(),
                defaultProposals = obj.optJSONArray("defaultProposals")?.objects()?.map(::readDefaultChange).orEmpty(),
                retentionDays = obj.getInt("retention"),
                managed = obj.getJSONArray("managed").strings().map(AppIdentity::parse).toSet() - formerExceptions,
                keywords = obj.getJSONArray("keywords").objects().map {
                    Keyword(it.getString("id"), it.getString("text"),
                        it.optJSONArray("scope")?.strings()?.map(AppIdentity::parse)?.toSet(), it.getBoolean("enabled"))
                },
                categories = obj.getJSONArray("categories").objects().map {
                    Category(it.getString("id"), it.getString("name"), it.getString("description"),
                        Action.valueOf(it.getString("action")))
                },
                classificationRules = obj.optJSONArray("classificationRules")?.objects()?.map(::readClassificationRule).orEmpty(),
                rules = obj.getJSONArray("rules").objects().map(::readRule),
                paused = obj.getJSONArray("paused").strings().toSet(),
                learningBlocked = obj.optJSONArray("learningBlocked")?.strings()?.toSet().orEmpty(),
                digest = obj.optBoolean("digest", true),
                digestCount = obj.optInt("digestCount", 10),
                digestHours = obj.optInt("digestHours", 6),
            )
        }
    }
}

fun JSONArray.strings() = List(length()) { getString(it) }
fun JSONArray.objects() = List(length()) { getJSONObject(it) }
fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else getString(key)

private fun Rule.json() = JSONObject().put("id", id).put("app", app?.key).put("category", category)
    .put("action", action.name).put("learned", learned).put("order", order).put("pinned", pinned)
    .put("contains", contains).put("channel", channel).put("channelName", channelName).put("aiCondition", aiCondition)
    .put("model", model)
    .put("evidenceCount", evidenceCount).put("dismissedCount", dismissedCount).put("openedCount", openedCount).put("learnedAt", learnedAt)

private fun readRule(obj: JSONObject) = Rule(
    obj.getString("id"), obj.stringOrNull("app")?.let(AppIdentity::parse), obj.stringOrNull("category"),
    Action.valueOf(obj.getString("action")), obj.getBoolean("learned"), obj.getInt("order"),
    obj.getBoolean("pinned"), obj.stringOrNull("contains"), obj.stringOrNull("model"),
    obj.optIntOrNull("evidenceCount"), obj.optIntOrNull("dismissedCount"), obj.optIntOrNull("openedCount"),
    if (obj.isNull("learnedAt")) null else obj.getLong("learnedAt"),
    obj.stringOrNull("channel"), obj.stringOrNull("channelName"), obj.stringOrNull("aiCondition"),
)

private fun ClassificationRule.json() = JSONObject()
    .put("id", id)
    .put("app", app?.key)
    .put("category", category)
    .put("learned", learned)
    .put("order", order)
    .put("pinned", pinned)
    .put("channel", channel)
    .put("channelName", channelName)
    .put("contains", contains)
    .put("aiCondition", aiCondition)
    .put("model", model)
    .put("evidenceCount", evidenceCount)
    .put("learnedAt", learnedAt)

private fun readClassificationRule(obj: JSONObject) = ClassificationRule(
    id = obj.getString("id"),
    app = obj.stringOrNull("app")?.let(AppIdentity::parse),
    category = obj.getString("category"),
    learned = obj.getBoolean("learned"),
    order = obj.optInt("order", 0),
    pinned = obj.optBoolean("pinned", false),
    channel = obj.stringOrNull("channel"),
    channelName = obj.stringOrNull("channelName"),
    contains = obj.stringOrNull("contains"),
    aiCondition = obj.stringOrNull("aiCondition"),
    model = obj.stringOrNull("model"),
    evidenceCount = obj.optIntOrNull("evidenceCount"),
    learnedAt = if (obj.isNull("learnedAt")) null else obj.getLong("learnedAt"),
)

private fun JSONObject.optIntOrNull(key: String): Int? = if (isNull(key)) null else getInt(key)

private fun DefaultChange.json() = JSONObject().put("category", category).put("action", action.name)
    .put("previousAction", previousAction.name).put("model", model)
    .put("managed", JSONArray(managed.map(AppIdentity::key).sorted()))
    .put("supporting", JSONArray(supporting.map(AppIdentity::key).sorted()))
    .put("count", count).put("dismissed", dismissed).put("opened", opened).put("fromAction", fromAction.name).put("invalidated", invalidated)

private fun readDefaultChange(obj: JSONObject) = DefaultChange(
    obj.getString("category"), Action.valueOf(obj.getString("action")), Action.valueOf(obj.getString("previousAction")),
    obj.getString("model"), obj.getJSONArray("managed").strings().map(AppIdentity::parse).toSet(),
    obj.getJSONArray("supporting").strings().map(AppIdentity::parse).toSet(),
    obj.getInt("count"), obj.getInt("dismissed"), obj.getInt("opened"),
    Action.valueOf(obj.optString("fromAction", obj.getString("previousAction"))), obj.optBoolean("invalidated", false),
)

package io.github.taehunkim.soriche.settings

import io.github.taehunkim.soriche.rules.*
import org.json.JSONArray
import org.json.JSONObject

data class Configuration(
    val version: Long = 0,
    val exceptionVersion: Long = 0,
    val automatic: Boolean = false,
    val collecting: Boolean = true,
    val learning: Boolean = true,
    val retentionDays: Int = 7,
    val managed: Set<AppIdentity> = emptySet(),
    val keywords: List<Keyword> = emptyList(),
    val categories: List<Category> = emptyList(),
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

    fun json(): String = JSONObject()
        .put("version", version).put("exceptionVersion", exceptionVersion)
        .put("automatic", automatic).put("collecting", collecting).put("learning", learning)
        .put("retention", retentionDays).put("managed", JSONArray(managed.map { it.key }))
        .put("apps", JSONArray())
        .put("keywords", JSONArray(keywords.map { kw ->
            JSONObject().put("id", kw.id).put("text", kw.text).put("normalized", kw.value)
                .put("enabled", kw.enabled).put("scope", kw.apps?.let { JSONArray(it.map(AppIdentity::key)) })
        }))
        .put("categories", JSONArray(categories.map {
            JSONObject().put("id", it.id).put("name", it.name).put("description", it.description).put("action", it.action.name)
        }))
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
    .put("action", action.name).put("learned", learned).put("order", order).put("pinned", pinned).put("contains", contains).put("model", model)

private fun readRule(obj: JSONObject) = Rule(
    obj.getString("id"), obj.stringOrNull("app")?.let(AppIdentity::parse), obj.stringOrNull("category"),
    Action.valueOf(obj.getString("action")), obj.getBoolean("learned"), obj.getInt("order"),
    obj.getBoolean("pinned"), obj.stringOrNull("contains"), obj.stringOrNull("model"),
)

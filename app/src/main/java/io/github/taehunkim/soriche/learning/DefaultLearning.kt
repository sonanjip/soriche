package io.github.taehunkim.soriche.learning

import io.github.taehunkim.soriche.archive.Sample
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.settings.DefaultChange

/** A category-wide change needs independent, consistent app-level learned decisions. */
internal fun defaultCandidate(
    config: Configuration, categoryId: String, action: Action, model: String,
    samples: List<Sample>, snapshots: List<Snapshot>,
): DefaultChange? {
    val category = config.categories.firstOrNull { it.id == categoryId } ?: return null
    if (config.defaultAction(category, model) == action || "category:$categoryId" in config.paused ||
        "category:$categoryId" in config.learningBlocked) return null
    val groups = samples.filter { it.category == categoryId }.groupBy { AppIdentity.parse(it.identity) }
    val supporting = groups.filter { (identity, group) ->
        val rule = config.rules.firstOrNull { it.learned && it.isCategoryWide && it.app == identity && it.category == categoryId }
        val counterexample = snapshots.any { row ->
            row.app == identity && (row.category == categoryId && row.feedback ||
                row.correctedCategory != null && !row.protected && row.exceptionId == null &&
                config.exception(row.app, row.fields) == null &&
                (row.category == categoryId || row.correctedCategory == categoryId))
        }
        rule != null && !rule.pinned && rule.id !in config.paused && rule.model == model && rule.action == action &&
            scopeKey(identity.key, categoryId) !in config.learningBlocked &&
            validEvidence(Proposal(identity.key, categoryId, action, group.size), group, counterexample)
    }
    if (supporting.size < 2 || (action == Action.REMOVE && supporting.keys != config.managed)) return null
    val evidence = supporting.values.flatten()
    return DefaultChange(categoryId, action, category.action, model, config.managed, supporting.keys,
        evidence.size, evidence.count { it.kind == "USER_DISMISSED" }, evidence.count { it.kind == "CLICK_REMOVED" },
        config.defaultAction(category, model))
}

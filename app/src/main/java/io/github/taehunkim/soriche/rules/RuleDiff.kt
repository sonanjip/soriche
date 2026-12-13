package io.github.taehunkim.soriche.rules

import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.settings.DefaultChange

internal sealed interface ConfigChange {
    data class RuleAdded(val rule: Rule) : ConfigChange
    data class RuleUpdated(
        val before: Rule,
        val after: Rule,
        val changes: List<RuleFieldChange>,
    ) : ConfigChange
    data class RuleRemoved(
        val rule: Rule,
        val matchedDefaultAction: Action? = null,
    ) : ConfigChange
    data class ClassificationRuleAdded(val rule: ClassificationRule) : ConfigChange
    data class ClassificationRuleUpdated(
        val before: ClassificationRule,
        val after: ClassificationRule,
        val changes: List<ClassificationFieldChange>,
    ) : ConfigChange
    data class ClassificationRuleRemoved(val rule: ClassificationRule) : ConfigChange
    data class DefaultAdded(val change: DefaultChange) : ConfigChange
    data class DefaultUpdated(val before: DefaultChange, val after: DefaultChange) : ConfigChange
    data class DefaultInvalidated(val change: DefaultChange) : ConfigChange
    data class DefaultReverted(val before: DefaultChange, val currentAction: Action) : ConfigChange
    data class CategoryChanged(val before: Category?, val after: Category?) : ConfigChange
    data class PauseChanged(
        val targetId: String,
        val rule: Rule?,
        val categoryId: String?,
        val paused: Boolean,
        val classificationRule: ClassificationRule? = null,
    ) : ConfigChange
}

internal sealed interface RuleFieldChange {
    data class ActionChanged(val before: Action, val after: Action) : RuleFieldChange
    data class ModelChanged(val before: String?, val after: String?) : RuleFieldChange
    data class SourceChanged(val beforeLearned: Boolean, val afterLearned: Boolean) : RuleFieldChange
    data class AppChanged(val before: AppIdentity?, val after: AppIdentity?) : RuleFieldChange
    data class CategoryChanged(val before: String?, val after: String?) : RuleFieldChange
    data class ChannelChanged(val before: String?, val after: String?) : RuleFieldChange
    data class ContainsChanged(val before: String?, val after: String?) : RuleFieldChange
    data class AiConditionChanged(val before: String?, val after: String?) : RuleFieldChange
    data class OrderChanged(val before: Int, val after: Int) : RuleFieldChange
    data class PinnedChanged(val before: Boolean, val after: Boolean) : RuleFieldChange
}

internal sealed interface ClassificationFieldChange {
    data class TargetCategoryChanged(val before: String, val after: String) : ClassificationFieldChange
    data class ModelChanged(val before: String?, val after: String?) : ClassificationFieldChange
    data class SourceChanged(val beforeLearned: Boolean, val afterLearned: Boolean) : ClassificationFieldChange
    data class AppChanged(val before: AppIdentity?, val after: AppIdentity?) : ClassificationFieldChange
    data class ChannelChanged(val before: String?, val after: String?) : ClassificationFieldChange
    data class ContainsChanged(val before: String?, val after: String?) : ClassificationFieldChange
    data class AiConditionChanged(val before: String?, val after: String?) : ClassificationFieldChange
    data class OrderChanged(val before: Int, val after: Int) : ClassificationFieldChange
    data class PinnedChanged(val before: Boolean, val after: Boolean) : ClassificationFieldChange
}

internal sealed interface UnreadRuleBadge {
    data class Added(val rule: Rule) : UnreadRuleBadge
    data class Updated(val before: Rule, val after: Rule, val changes: List<RuleFieldChange>) : UnreadRuleBadge
}

internal sealed interface UnreadClassificationBadge {
    data class Added(val rule: ClassificationRule) : UnreadClassificationBadge
    data class Updated(
        val before: ClassificationRule,
        val after: ClassificationRule,
        val changes: List<ClassificationFieldChange>,
    ) : UnreadClassificationBadge
}

internal data class UnreadDefaultBadge(val beforeAction: Action, val afterAction: Action)

internal data class UnreadChanges(
    val rules: Map<String, UnreadRuleBadge> = emptyMap(),
    val classificationRules: Map<String, UnreadClassificationBadge> = emptyMap(),
    val defaults: Map<String, UnreadDefaultBadge> = emptyMap(),
)

internal fun diffRuleFields(before: Rule, after: Rule): List<RuleFieldChange> = buildList {
    if (before.action != after.action) add(RuleFieldChange.ActionChanged(before.action, after.action))
    if (before.model != after.model) add(RuleFieldChange.ModelChanged(before.model, after.model))
    if (before.learned != after.learned) add(RuleFieldChange.SourceChanged(before.learned, after.learned))
    if (before.app != after.app) add(RuleFieldChange.AppChanged(before.app, after.app))
    if (before.category != after.category) add(RuleFieldChange.CategoryChanged(before.category, after.category))
    if (before.channel != after.channel) add(RuleFieldChange.ChannelChanged(before.channelName ?: before.channel, after.channelName ?: after.channel))
    if (before.contains != after.contains) add(RuleFieldChange.ContainsChanged(before.contains, after.contains))
    if (before.aiCondition != after.aiCondition) add(RuleFieldChange.AiConditionChanged(before.aiCondition, after.aiCondition))
    if (before.order != after.order) add(RuleFieldChange.OrderChanged(before.order, after.order))
    if (before.pinned != after.pinned) add(RuleFieldChange.PinnedChanged(before.pinned, after.pinned))
}

internal fun diffClassificationFields(
    before: ClassificationRule,
    after: ClassificationRule,
): List<ClassificationFieldChange> = buildList {
    if (before.category != after.category) add(ClassificationFieldChange.TargetCategoryChanged(before.category, after.category))
    if (before.model != after.model) add(ClassificationFieldChange.ModelChanged(before.model, after.model))
    if (before.learned != after.learned) add(ClassificationFieldChange.SourceChanged(before.learned, after.learned))
    if (before.app != after.app) add(ClassificationFieldChange.AppChanged(before.app, after.app))
    if (before.channel != after.channel) add(ClassificationFieldChange.ChannelChanged(before.channelName ?: before.channel, after.channelName ?: after.channel))
    if (before.contains != after.contains) add(ClassificationFieldChange.ContainsChanged(before.contains, after.contains))
    if (before.aiCondition != after.aiCondition) add(ClassificationFieldChange.AiConditionChanged(before.aiCondition, after.aiCondition))
    if (before.order != after.order) add(ClassificationFieldChange.OrderChanged(before.order, after.order))
    if (before.pinned != after.pinned) add(ClassificationFieldChange.PinnedChanged(before.pinned, after.pinned))
}

internal fun diffConfiguration(
    previous: Configuration,
    current: Configuration,
    learnedRemoval: Boolean = false,
): List<ConfigChange> = buildList {
    val oldCategories = previous.categories.associateBy { it.id }
    val newCategories = current.categories.associateBy { it.id }
    (oldCategories.keys + newCategories.keys).forEach { id ->
        val before = oldCategories[id]
        val after = newCategories[id]
        if (before != after) add(ConfigChange.CategoryChanged(before, after))
    }

    (previous.paused + current.paused)
        .filter { (it in previous.paused) != (it in current.paused) }
        .forEach { id ->
            val rule = (current.rules + previous.rules).firstOrNull { it.id == id }
            val classificationRule = (current.classificationRules + previous.classificationRules).firstOrNull { it.id == id }
            val categoryId = if (id.startsWith("category:")) id.removePrefix("category:") else null
            add(ConfigChange.PauseChanged(id, rule, categoryId, paused = id in current.paused, classificationRule = classificationRule))
        }

    (previous.defaultChanges.map { it.category } + current.defaultChanges.map { it.category })
        .distinct()
        .forEach { id ->
            val before = previous.defaultChanges.firstOrNull { it.category == id }
            val after = current.defaultChanges.firstOrNull { it.category == id }
            if (before != after) {
                when {
                    before == null && after != null -> add(ConfigChange.DefaultAdded(after))
                    before != null && after == null -> {
                        val currentAction = current.categories.firstOrNull { it.id == id }?.action ?: before.previousAction
                        add(ConfigChange.DefaultReverted(before, currentAction))
                    }
                    before != null && after != null -> {
                        if (!before.invalidated && after.invalidated && before.action == after.action) {
                            add(ConfigChange.DefaultInvalidated(after))
                        } else {
                            add(ConfigChange.DefaultUpdated(before, after))
                        }
                    }
                }
            }
        }

    val oldClassification = previous.classificationRules.associateBy { it.id }
    val newClassification = current.classificationRules.associateBy { it.id }
    (oldClassification.keys + newClassification.keys).forEach { id ->
        val before = oldClassification[id]
        val after = newClassification[id]
        if (before != after) {
            when {
                before == null && after != null -> add(ConfigChange.ClassificationRuleAdded(after))
                before != null && after == null -> add(ConfigChange.ClassificationRuleRemoved(before))
                before != null && after != null ->
                    add(ConfigChange.ClassificationRuleUpdated(before, after, diffClassificationFields(before, after)))
            }
        }
    }

    val oldRules = previous.rules.associateBy { it.id }
    val newRules = current.rules.associateBy { it.id }
    (oldRules.keys + newRules.keys).forEach { id ->
        val before = oldRules[id]
        val after = newRules[id]
        if (before != after) {
            when {
                before == null && after != null -> add(ConfigChange.RuleAdded(after))
                before != null && after == null -> {
                    val matchedDefault = if (before.learned && before.isCategoryWide && learnedRemoval && before.category != null) {
                        effectiveDefaultAction(current, before.category, before.model)
                    } else null
                    add(ConfigChange.RuleRemoved(before, matchedDefault))
                }
                before != null && after != null -> {
                    add(ConfigChange.RuleUpdated(before, after, diffRuleFields(before, after)))
                }
            }
        }
    }
}

private fun effectiveDefaultAction(config: Configuration, categoryId: String, model: String?): Action? {
    val category = config.categories.firstOrNull { it.id == categoryId } ?: return null
    val active = config.defaultChanges.firstOrNull {
        it.category == categoryId && !it.invalidated && it.previousAction == category.action &&
            (model == null || it.model == model)
    }
    return active?.action ?: category.action
}

/**
 * Summarizes net unread rule, classification-rule, and learned-default changes from history versions ordered newest-first.
 */
internal fun unreadChanges(
    versionsDesc: List<Pair<Long, Configuration>>,
    unreadVersions: Set<Long>,
): UnreadChanges {
    if (unreadVersions.isEmpty() || versionsDesc.size < 2) return UnreadChanges()
    val ascending = versionsDesc.asReversed()
    val rules = linkedMapOf<String, UnreadRuleBadge>()
    val classificationRules = linkedMapOf<String, UnreadClassificationBadge>()
    val defaults = linkedMapOf<String, UnreadDefaultBadge>()

    for (index in 1 until ascending.size) {
        val (version, current) = ascending[index]
        val previous = ascending[index - 1].second
        val isUnread = version in unreadVersions
        val changes = diffConfiguration(previous, current)
        changes.forEach { change ->
            when (change) {
                is ConfigChange.RuleAdded -> {
                    if (isUnread) rules[change.rule.id] = UnreadRuleBadge.Added(change.rule)
                }
                is ConfigChange.RuleUpdated -> {
                    val existing = rules[change.after.id]
                    if (isUnread) {
                        when (existing) {
                            is UnreadRuleBadge.Added -> rules[change.after.id] = UnreadRuleBadge.Added(change.after)
                            is UnreadRuleBadge.Updated -> {
                                val combined = diffRuleFields(existing.before, change.after)
                                if (combined.isEmpty()) rules.remove(change.after.id)
                                else rules[change.after.id] = UnreadRuleBadge.Updated(existing.before, change.after, combined)
                            }
                            null -> if (change.changes.isNotEmpty()) {
                                rules[change.after.id] = UnreadRuleBadge.Updated(change.before, change.after, change.changes)
                            }
                        }
                    } else if (existing != null) {
                        when (existing) {
                            is UnreadRuleBadge.Added -> rules[change.after.id] = UnreadRuleBadge.Added(change.after)
                            is UnreadRuleBadge.Updated -> {
                                val combined = diffRuleFields(existing.before, change.after)
                                if (combined.isEmpty()) rules.remove(change.after.id)
                                else rules[change.after.id] = UnreadRuleBadge.Updated(existing.before, change.after, combined)
                            }
                        }
                    }
                }
                is ConfigChange.RuleRemoved -> rules.remove(change.rule.id)
                is ConfigChange.ClassificationRuleAdded -> {
                    if (isUnread) classificationRules[change.rule.id] = UnreadClassificationBadge.Added(change.rule)
                }
                is ConfigChange.ClassificationRuleUpdated -> {
                    val existing = classificationRules[change.after.id]
                    if (isUnread) {
                        when (existing) {
                            is UnreadClassificationBadge.Added -> classificationRules[change.after.id] = UnreadClassificationBadge.Added(change.after)
                            is UnreadClassificationBadge.Updated -> {
                                val combined = diffClassificationFields(existing.before, change.after)
                                if (combined.isEmpty()) classificationRules.remove(change.after.id)
                                else classificationRules[change.after.id] = UnreadClassificationBadge.Updated(existing.before, change.after, combined)
                            }
                            null -> if (change.changes.isNotEmpty()) {
                                classificationRules[change.after.id] = UnreadClassificationBadge.Updated(change.before, change.after, change.changes)
                            }
                        }
                    } else if (existing != null) {
                        when (existing) {
                            is UnreadClassificationBadge.Added -> classificationRules[change.after.id] = UnreadClassificationBadge.Added(change.after)
                            is UnreadClassificationBadge.Updated -> {
                                val combined = diffClassificationFields(existing.before, change.after)
                                if (combined.isEmpty()) classificationRules.remove(change.after.id)
                                else classificationRules[change.after.id] = UnreadClassificationBadge.Updated(existing.before, change.after, combined)
                            }
                        }
                    }
                }
                is ConfigChange.ClassificationRuleRemoved -> classificationRules.remove(change.rule.id)
                is ConfigChange.DefaultAdded -> {
                    if (isUnread) defaults[change.change.category] = UnreadDefaultBadge(change.change.fromAction, change.change.action)
                }
                is ConfigChange.DefaultUpdated -> {
                    val existing = defaults[change.after.category]
                    if (isUnread) {
                        val origin = existing?.beforeAction ?: change.before.action
                        if (origin == change.after.action) defaults.remove(change.after.category)
                        else defaults[change.after.category] = UnreadDefaultBadge(origin, change.after.action)
                    } else if (existing != null) {
                        if (existing.beforeAction == change.after.action) defaults.remove(change.after.category)
                        else defaults[change.after.category] = UnreadDefaultBadge(existing.beforeAction, change.after.action)
                    }
                }
                is ConfigChange.DefaultReverted -> defaults.remove(change.before.category)
                is ConfigChange.DefaultInvalidated -> defaults.remove(change.change.category)
                is ConfigChange.CategoryChanged, is ConfigChange.PauseChanged -> Unit
            }
        }
    }
    return UnreadChanges(rules = rules, classificationRules = classificationRules, defaults = defaults)
}

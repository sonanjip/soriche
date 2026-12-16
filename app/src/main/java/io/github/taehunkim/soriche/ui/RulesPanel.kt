package io.github.taehunkim.soriche.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.*
import io.github.taehunkim.soriche.archive.LearningRun
import io.github.taehunkim.soriche.archive.RuleVersion
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.learning.LearningOutcome
import io.github.taehunkim.soriche.learning.LearningSummary
import io.github.taehunkim.soriche.learning.VersionEvidence
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.UUID

internal fun formatChannelDisplay(channelId: String?, channelName: String?): String? {
    val id = channelId?.takeIf(String::isNotBlank) ?: return null
    val name = channelName?.takeIf { it.isNotBlank() && it != id }
    return if (name != null) "$name ($id)" else id
}

@Composable
internal fun RulesPanel(
    app: SoricheApp,
    config: Configuration,
    records: List<Snapshot>,
    versions: List<RuleVersion>,
    onOpenHistory: () -> Unit,
    mutate: Mutate,
) {
    var rule by remember { mutableStateOf<Rule?>(null) }
    var classificationRule by remember { mutableStateOf<ClassificationRule?>(null) }
    var category by remember { mutableStateOf<Category?>(null) }
    val reason = stringResource(R.string.edit)
    val addRule = stringResource(R.string.new_rule)
    val run by app.dao.observeRun().collectAsStateWithLifecycle(null)
    val learningFailure by remember(app) { app.dao.observeCurrentLearningFailure() }.collectAsStateWithLifecycle(null)
    var activeModel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(config.version) {
        activeModel = runCatching { app.models.decisionModel() }.getOrNull()
        activeModel?.let { app.observeDecisionModel(it) }
    }
    val unread = remember(versions) {
        val parsed = versions.map { it.version to Configuration.read(it.configuration) }
        val unreadIds = versions.filter { it.unread }.mapTo(mutableSetOf()) { it.version }
        unreadChanges(parsed, unreadIds)
    }

    Form {
        LearningRunCard(
            run = run,
            config = config,
            hasUnreadHistory = versions.any { it.unread },
            onOpenHistory = onOpenHistory,
        )
        learningFailure?.let { failed ->
            Text(stringResource(R.string.failure_last_learning, stringResource(failed.reason)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (config.defaultProposals.isNotEmpty()) Heading(R.string.rules_pending_review)
        config.defaultProposals.forEach { proposal ->
            val categoryName = config.categories.find { it.id == proposal.category }?.name ?: proposal.category
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.default_proposal, categoryName,
                        stringResource(proposal.fromAction.label), stringResource(proposal.action.label)),
                        style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.learning_evidence, proposal.count, proposal.dismissed, proposal.opened))
                    val supportingNames = proposal.supporting.sortedBy { it.key }.map {
                        appName(it, config.managed.count { candidate -> candidate.pkg == it.pkg } > 1)
                    }
                    if (supportingNames.isNotEmpty()) {
                        Text(stringResource(R.string.diff_supporting_apps, supportingNames.joinToString(", ")))
                    }
                    Row {
                        TextButton(onClick = { mutate { app.reviewDefault(proposal, true) } }) { Text(stringResource(R.string.apply_proposal)) }
                        TextButton(onClick = { mutate { app.reviewDefault(proposal, false) } }) { Text(stringResource(R.string.reject_proposal)) }
                    }
                }
            }
        }
        Heading(R.string.category)
        Button(onClick = { category = Category(UUID.randomUUID().toString(), "", "") }, enabled = config.categories.size < 32) {
            Text(stringResource(R.string.new_category))
        }
        config.categories.forEach { item ->
            unread.defaults[item.id]?.let { badge ->
                Text(
                    stringResource(
                        R.string.badge_recently_updated,
                        stringResource(badge.beforeAction.label),
                        stringResource(badge.afterAction.label),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(item.name, style = MaterialTheme.typography.titleMedium)
            Text(item.description)
            Text(stringResource(if ("category:${item.id}" in config.paused) R.string.paused else item.action.label))
            config.defaultChanges.firstOrNull { it.category == item.id }?.let { change ->
                if (!change.invalidated && activeModel == change.model && config.managed == change.managed && item.action == change.previousAction)
                    Text(stringResource(R.string.learned_default, stringResource(change.action.label)))
                else Text(stringResource(R.string.learned_default_inactive))
            }
            Row {
                TextButton(onClick = { category = item }) { Text(stringResource(R.string.edit)) }
                if ("category:${item.id}" in config.paused) TextButton(onClick = {
                    mutate { app.edit(reason) { it.copy(paused = it.paused - "category:${item.id}") } }
                }) { Text(stringResource(R.string.resume)) }
            }
            HorizontalDivider()
        }

        Heading(R.string.classification_rules)
        Text(stringResource(R.string.classification_rules_help), style = MaterialTheme.typography.bodySmall)
        val defaultCategoryId = config.categories.firstOrNull()?.id.orEmpty()
        Button(
            onClick = {
                classificationRule = ClassificationRule(
                    id = UUID.randomUUID().toString(),
                    app = config.managed.minByOrNull(AppIdentity::key),
                    category = defaultCategoryId,
                    learned = false,
                    order = config.classificationRules.size,
                )
            },
            enabled = config.categories.isNotEmpty(),
        ) {
            Text(stringResource(R.string.new_classification_rule))
        }
        config.classificationRules.sortedWith(compareBy<ClassificationRule> { it.learned }.thenBy { it.order }).forEach { item ->
            unread.classificationRules[item.id]?.let { badge ->
                ClassificationUnreadBadgeText(badge, config)
            }
            val appLabel = item.app?.let { appName(it, config.managed.count { candidate -> candidate.pkg == it.pkg } > 1) }
                ?: stringResource(R.string.all)
            val targetName = config.categories.find { it.id == item.category }?.name ?: item.category
            Text(
                stringResource(if (item.learned) R.string.rule_type_learned else R.string.rule_type_manual),
                style = MaterialTheme.typography.labelMedium,
            )
            Text(stringResource(R.string.rule_app_condition, appLabel))
            formatChannelDisplay(item.channel, item.channelName)?.let {
                Text(stringResource(R.string.rule_channel_condition, it))
            }
            item.contains?.let { Text(stringResource(R.string.rule_keyword_condition, it)) }
            item.aiCondition?.let { Text(stringResource(R.string.rule_ai_condition, it)) }
            val paused = item.id in config.paused
            Text(if (paused) stringResource(R.string.paused) else stringResource(R.string.classification_rule_target, targetName))
            if (item.pinned) Text(stringResource(R.string.pinned))
            if (records.isNotEmpty() && item.aiCondition == null) {
                val matchedCount = remember(records, item) {
                    records.take(100).count { item.matchesDeterministic(it.app, it.channel, it.searchableFields) }
                }
                Text(stringResource(R.string.preview, matchedCount), style = MaterialTheme.typography.bodySmall)
            }
            if (item.learned) {
                if (item.evidenceCount != null) {
                    Text(stringResource(R.string.classification_evidence, item.evidenceCount), style = MaterialTheme.typography.bodySmall)
                }
                item.learnedAt?.let {
                    Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)),
                        style = MaterialTheme.typography.bodySmall)
                }
                if (item.aiCondition != null) {
                    if (activeModel == null) Text(stringResource(R.string.learned_model_unknown))
                    else if (item.model != activeModel) Text(stringResource(R.string.learned_model_inactive))
                }
            }
            Row {
                TextButton(onClick = { classificationRule = item }) { Text(stringResource(R.string.edit)) }
                TextButton(onClick = {
                    mutate { app.edit(reason) { it.copy(paused = if (paused) it.paused - item.id else it.paused + item.id) } }
                }) { Text(stringResource(if (paused) R.string.resume else R.string.pause)) }
                TextButton(onClick = {
                    mutate { app.edit(reason) { it.copy(classificationRules = it.classificationRules.filterNot { r -> r.id == item.id }) } }
                }) { Text(stringResource(R.string.delete)) }
            }
            HorizontalDivider()
        }

        Heading(R.string.manual)
        Button(onClick = { rule = Rule(UUID.randomUUID().toString(), null, null, Action.KEEP, false, config.rules.size) }) {
            Text(addRule)
        }
        listOf(false, true).forEach { learned ->
            if (learned) Heading(R.string.learned)
            config.rules.filter { it.learned == learned }.sortedBy(Rule::order).forEach { item ->
                unread.rules[item.id]?.let { badge ->
                    RuleUnreadBadgeText(badge)
                }
                val appLabel = item.app?.let { appName(it, config.managed.count { candidate -> candidate.pkg == it.pkg } > 1) }
                    ?: stringResource(R.string.all)
                val categoryLabel = config.categories.find { it.id == item.category }?.name ?: stringResource(R.string.all)
                val paused = item.id in config.paused
                Text(
                    stringResource(if (paused) R.string.paused else item.action.label),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(stringResource(R.string.rule_app_condition, appLabel))
                Text(if (item.category == null) stringResource(R.string.rule_all_categories)
                    else stringResource(R.string.rule_category_condition, categoryLabel))
                formatChannelDisplay(item.channel, item.channelName)?.let {
                    Text(stringResource(R.string.rule_channel_condition, it))
                }
                item.contains?.let { Text(stringResource(R.string.rule_keyword_condition, it)) }
                item.aiCondition?.let { Text(stringResource(R.string.rule_ai_condition, it)) }
                if (item.pinned) Text(stringResource(R.string.pinned))
                if (records.isNotEmpty() && item.aiCondition == null) {
                    val matchedCount = remember(records, item) {
                        records.take(100).count {
                            item.matchesDeterministic(it.app, it.displayCategory, it.searchableFields, it.channel)
                        }
                    }
                    Text(stringResource(R.string.preview, matchedCount), style = MaterialTheme.typography.bodySmall)
                }
                if (item.learned) {
                    if (item.evidenceCount != null && item.dismissedCount != null && item.openedCount != null)
                        Text(stringResource(R.string.learning_evidence, item.evidenceCount, item.dismissedCount, item.openedCount))
                    else Text(stringResource(R.string.learning_evidence_unavailable))
                    item.learnedAt?.let { Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))) }
                    if (activeModel == null) Text(stringResource(R.string.learned_model_unknown))
                    else if (item.model != activeModel) Text(stringResource(R.string.learned_model_inactive))
                }
                Row {
                    TextButton(onClick = { rule = item }) { Text(stringResource(R.string.edit)) }
                    TextButton(onClick = {
                        mutate { app.edit(reason) { it.copy(paused = if (paused) it.paused - item.id else it.paused + item.id) } }
                    }) { Text(stringResource(if (paused) R.string.resume else R.string.pause)) }
                    TextButton(onClick = { mutate { app.edit(reason) { it.copy(rules = it.rules.filterNot { r -> r.id == item.id }) } } }) {
                        Text(stringResource(R.string.delete))
                    }
                }
                HorizontalDivider()
            }
        }
    }
    category?.let { original ->
        var name by remember(original.id) { mutableStateOf(original.name) }
        var description by remember(original.id) { mutableStateOf(original.description) }
        var action by remember(original.id) { mutableStateOf(original.action) }
        Editor(R.string.category, { category = null }, name.isNotBlank() && name.length <= 60 && description.length <= 300,
            save = {
                val updated = original.copy(name = name.trim(), description = description.trim(), action = action)
                mutate { app.edit(reason) { value ->
                    if (value.categories.any { it.id == original.id }) value.copy(categories = value.categories.map {
                        if (it.id != original.id) it else updated.copy(
                            name = if (updated.name == original.name) it.name else updated.name,
                            description = if (updated.description == original.description) it.description else updated.description,
                        )
                    }) else if (value.categories.size < 32) value.copy(categories = value.categories + updated) else value
                } }
            }) {
            Field(R.string.name, name) { name = it }
            Field(R.string.description, description) { description = it }
            ActionChoice(action) { action = it }
        }
    }
    classificationRule?.let { original ->
        ClassificationRuleEditor(config, original, { classificationRule = null }, app = app, records = records) { edited ->
            mutate {
                app.edit(reason) {
                    it.copy(classificationRules = it.classificationRules.filterNot { r -> r.id == edited.id } + edited)
                }
            }
        }
    }
    rule?.let { original ->
        RuleEditor(config, original, { rule = null }, app = app, records = records) { edited ->
            mutate { app.edit(reason) { it.copy(rules = it.rules.filterNot { r -> r.id == edited.id } + edited) } }
        }
    }
}

@Composable
private fun LearningRunCard(
    run: LearningRun?,
    config: Configuration,
    hasUnreadHistory: Boolean,
    onOpenHistory: () -> Unit,
) {
    val runLabel = when (run?.status) {
        "RUNNING" -> R.string.run_running
        "APPLIED" -> R.string.run_applied
        "REJECTED" -> R.string.run_rejected
        "SUGGESTED" -> R.string.run_suggested
        "UNCHANGED" -> R.string.run_unchanged
        else -> null
    } ?: return
    val summary = remember(run?.proposal) { LearningSummary.parse(run?.proposal) }
    val border = if (hasUnreadHistory) BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        else CardDefaults.outlinedCardBorder()
    OutlinedCard(Modifier.fillMaxWidth(), border = border) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(runLabel), style = MaterialTheme.typography.titleSmall)
            if (summary != null) {
                val identity = runCatching { AppIdentity.parse(summary.identity) }.getOrNull()
                val appLabel = identity?.let {
                    appName(it, config.managed.count { candidate -> candidate.pkg == it.pkg } > 1)
                } ?: summary.identity
                val categoryLabel = config.categories.find { it.id == summary.category }?.name ?: summary.category
                val none = stringResource(R.string.none)
                val extraConditions = buildList {
                    formatChannelDisplay(summary.channel, summary.channelName)?.let {
                        add(stringResource(R.string.rule_channel_condition, it))
                    }
                    summary.contains?.let { add(stringResource(R.string.rule_keyword_condition, it)) }
                    summary.aiCondition?.let { add(stringResource(R.string.rule_ai_condition, it)) }
                }
                when (summary.outcome) {
                    LearningOutcome.RULE_ADDED -> {
                        Text(stringResource(R.string.change_learned_added),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text((listOf(appLabel, stringResource(R.string.rule_category_condition, categoryLabel)) + extraConditions).joinToString(" · "))
                        Text(stringResource(R.string.diff_action_single, stringResource(summary.action.label)))
                    }
                    LearningOutcome.RULE_UPDATED -> {
                        Text(stringResource(R.string.change_learned_updated),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text((listOf(appLabel, stringResource(R.string.rule_category_condition, categoryLabel)) + extraConditions).joinToString(" · "))
                        val prev = summary.previousAction
                        Text(if (prev != null) stringResource(R.string.diff_action, stringResource(prev.label), stringResource(summary.action.label))
                            else stringResource(R.string.diff_action_single, stringResource(summary.action.label)))
                    }
                    LearningOutcome.RULE_MODEL_UPDATED -> {
                        Text(stringResource(R.string.change_learned_model_updated),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text((listOf(appLabel, stringResource(R.string.rule_category_condition, categoryLabel)) + extraConditions).joinToString(" · "))
                        Text(stringResource(R.string.diff_action_single, stringResource(summary.action.label)))
                        Text(stringResource(R.string.diff_model, summary.previousModel ?: none, summary.model ?: none),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    LearningOutcome.RULE_REMOVED_MATCHED_DEFAULT -> {
                        Text(stringResource(R.string.change_learned_removed_default),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text((listOf(appLabel, stringResource(R.string.rule_category_condition, categoryLabel)) + extraConditions).joinToString(" · "))
                        val prev = summary.previousAction
                        Text(if (prev != null) stringResource(R.string.diff_default_matched, stringResource(prev.label), stringResource(summary.action.label))
                            else stringResource(R.string.diff_action_single, stringResource(summary.action.label)))
                    }
                    LearningOutcome.CLASSIFICATION_ADDED, LearningOutcome.CLASSIFICATION_UPDATED -> {
                        Text(
                            stringResource(
                                if (summary.outcome == LearningOutcome.CLASSIFICATION_ADDED) R.string.change_cls_learned_added
                                else R.string.change_cls_learned_updated,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text((listOf(appLabel) + extraConditions).joinToString(" · "))
                        Text(stringResource(R.string.classification_rule_target, categoryLabel))
                        Text(stringResource(R.string.classification_evidence, summary.count), style = MaterialTheme.typography.bodySmall)
                    }
                    LearningOutcome.UNCHANGED -> {
                        Text(stringResource(R.string.run_summary_unchanged, appLabel, categoryLabel,
                            stringResource(summary.action.label)))
                        if (extraConditions.isNotEmpty()) Text(extraConditions.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    }
                    LearningOutcome.SUGGESTED -> {
                        Text(stringResource(R.string.suggested_scope, appLabel, categoryLabel,
                            stringResource(summary.action.label), summary.count))
                        if (extraConditions.isNotEmpty()) Text(extraConditions.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (summary.outcome !in setOf(LearningOutcome.CLASSIFICATION_ADDED, LearningOutcome.CLASSIFICATION_UPDATED) &&
                    summary.dismissed != null && summary.opened != null
                ) {
                    Text(stringResource(R.string.learning_evidence, summary.count, summary.dismissed, summary.opened),
                        style = MaterialTheme.typography.bodySmall)
                }
                summary.defaultOutcome?.takeIf { it.applied }?.let { def ->
                    val defCategory = config.categories.find { it.id == def.category }?.name ?: def.category
                    Text(
                        stringResource(if (def.reverted) R.string.change_default_reverted else R.string.change_default_added),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text("$defCategory · ${stringResource(def.fromAction.label)} → ${stringResource(def.toAction.label)}")
                    Text(stringResource(R.string.learning_evidence, def.count, def.dismissed, def.opened),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (run?.status == "APPLIED" || hasUnreadHistory) {
                TextButton(onClick = onOpenHistory, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.view_history))
                }
            }
        }
    }
}

@Composable
private fun RuleUnreadBadgeText(badge: UnreadRuleBadge) {
    val none = stringResource(R.string.none)
    val label = when (badge) {
        is UnreadRuleBadge.Added -> stringResource(R.string.badge_newly_added)
        is UnreadRuleBadge.Updated -> {
            val actionChange = badge.changes.filterIsInstance<RuleFieldChange.ActionChanged>().firstOrNull()
            val modelChange = badge.changes.filterIsInstance<RuleFieldChange.ModelChanged>().firstOrNull()
            when {
                actionChange != null -> stringResource(
                    R.string.badge_recently_updated,
                    stringResource(actionChange.before.label),
                    stringResource(actionChange.after.label),
                )
                modelChange != null -> stringResource(
                    R.string.badge_recently_model_updated,
                    modelChange.before ?: none,
                    modelChange.after ?: none,
                )
                else -> stringResource(R.string.badge_recently_changed)
            }
        }
    }
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ClassificationUnreadBadgeText(badge: UnreadClassificationBadge, config: Configuration) {
    val label = when (badge) {
        is UnreadClassificationBadge.Added -> stringResource(R.string.badge_newly_added)
        is UnreadClassificationBadge.Updated -> {
            val targetChange = badge.changes.filterIsInstance<ClassificationFieldChange.TargetCategoryChanged>().firstOrNull()
            if (targetChange != null) {
                val beforeName = config.categories.find { it.id == targetChange.before }?.name ?: targetChange.before
                val afterName = config.categories.find { it.id == targetChange.after }?.name ?: targetChange.after
                stringResource(R.string.badge_recently_updated, beforeName, afterName)
            } else stringResource(R.string.badge_recently_changed)
        }
    }
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

private fun observedChannelsFor(
    identity: AppIdentity?,
    records: List<Snapshot>,
    currentChannel: String?,
    currentChannelName: String?,
): List<Pair<String, String?>> {
    val map = linkedMapOf<String, String?>()
    if (!currentChannel.isNullOrBlank()) {
        map[currentChannel] = currentChannelName
    }
    records.forEach { row ->
        if ((identity == null || row.app == identity) && !row.channel.isNullOrBlank()) {
            val ch = row.channel
            val existingName = map[ch]
            if (ch !in map || (existingName.isNullOrBlank() && !row.channelName.isNullOrBlank())) {
                map[ch] = row.channelName
            }
        }
    }
    return map.entries.map { it.key to it.value }
}

@Composable
internal fun ClassificationRuleEditor(
    config: Configuration,
    original: ClassificationRule,
    close: () -> Unit,
    app: SoricheApp? = null,
    records: List<Snapshot> = emptyList(),
    save: (ClassificationRule) -> Unit,
) {
    var identity by remember(original.id) { mutableStateOf(original.app) }
    var targetCategory by remember(original.id) {
        mutableStateOf(original.category.ifBlank { config.categories.firstOrNull()?.id.orEmpty() })
    }
    var channel by remember(original.id) { mutableStateOf(original.channel) }
    var channelName by remember(original.id) { mutableStateOf(original.channelName) }
    var contains by remember(original.id) { mutableStateOf(original.contains.orEmpty()) }
    var aiCondition by remember(original.id) { mutableStateOf(original.aiCondition.orEmpty()) }
    var order by remember(original.id) { mutableStateOf(original.order.toString()) }
    var pinned by remember(original.id) { mutableStateOf(original.pinned) }
    val all = stringResource(R.string.all)

    val cleanContains = contains.trim().takeIf(String::isNotBlank)
    val cleanAi = aiCondition.trim().takeIf(String::isNotBlank)
    val containsValid = cleanContains == null || validConditionText(cleanContains, 60) != null
    val aiValid = cleanAi == null || validConditionText(cleanAi, 80) != null
    val hasCondition = !channel.isNullOrBlank() || cleanContains != null || cleanAi != null
    val validSave = order.toIntOrNull() != null &&
        config.categories.any { it.id == targetCategory } &&
        containsValid && aiValid && hasCondition

    val channels = remember(identity, records, original.channel, original.channelName) {
        observedChannelsFor(identity, records, original.channel, original.channelName)
    }

    Editor(R.string.classification_rule_label, close, validSave, save = {
        save(
            original.copy(
                app = identity,
                category = targetCategory,
                learned = false,
                order = order.toInt(),
                pinned = pinned,
                channel = channel,
                channelName = channel?.let { ch -> channels.firstOrNull { it.first == ch }?.second ?: channelName },
                contains = cleanContains,
                aiCondition = cleanAi,
                model = null,
            ),
        )
    }) {
        Choice(stringResource(R.string.app), identity?.let { appName(it, config.managed.count { c -> c.pkg == it.pkg } > 1) } ?: all,
            listOf(null to all) + config.managed.sortedBy(AppIdentity::key).map {
                it to appName(it, config.managed.count { c -> c.pkg == it.pkg } > 1)
            }) {
            if (identity != it) {
                identity = it
                channel = null
                channelName = null
            }
        }
        if (channels.isNotEmpty() || channel != null) {
            Choice(
                stringResource(R.string.channel_field),
                formatChannelDisplay(channel, channelName) ?: all,
                listOf((null to null) to all) + channels.map { (id, name) -> (id to name) to (formatChannelDisplay(id, name) ?: id) },
            ) { (id, name) ->
                channel = id
                channelName = name
            }
        }
        Field(R.string.contains, contains) { contains = it }
        Field(R.string.ai_condition_field, aiCondition) { aiCondition = it }
        if (!hasCondition) {
            Text(stringResource(R.string.classification_condition_required), style = MaterialTheme.typography.bodySmall)
        }
        Choice(
            stringResource(R.string.category),
            config.categories.find { it.id == targetCategory }?.name ?: targetCategory,
            config.categories.map { it.id to it.name },
        ) { targetCategory = it }
        Field(R.string.order, order) { order = it }
        Toggle(stringResource(R.string.pinned), pinned) { pinned = it }

        if (records.isNotEmpty() && hasCondition && containsValid) {
            val previewRule = ClassificationRule(
                id = original.id,
                app = identity,
                category = targetCategory,
                learned = false,
                channel = channel,
                contains = cleanContains,
                aiCondition = cleanAi,
            )
            val detMatches = remember(records, identity, channel, cleanContains, cleanAi) {
                records.take(100).filter { previewRule.matchesDeterministic(it.app, it.channel, it.searchableFields) }
            }
            ArchiveConditionPreview(
                app = app,
                deterministicMatches = detMatches,
                aiCondition = cleanAi?.takeIf { aiValid },
                scopeKey = listOf(identity?.key, channel, cleanContains, cleanAi),
            )
        }
    }
}

@Composable
internal fun RuleEditor(
    config: Configuration,
    original: Rule,
    close: () -> Unit,
    app: SoricheApp? = null,
    records: List<Snapshot> = emptyList(),
    save: (Rule) -> Unit,
) {
    var identity by remember(original.id) { mutableStateOf(original.app) }
    var category by remember(original.id) { mutableStateOf(original.category) }
    var channel by remember(original.id) { mutableStateOf(original.channel) }
    var channelName by remember(original.id) { mutableStateOf(original.channelName) }
    var action by remember(original.id) { mutableStateOf(original.action) }
    var order by remember(original.id) { mutableStateOf(original.order.toString()) }
    var contains by remember(original.id) { mutableStateOf(original.contains.orEmpty()) }
    var aiCondition by remember(original.id) { mutableStateOf(original.aiCondition.orEmpty()) }
    var pinned by remember(original.id) { mutableStateOf(original.pinned) }
    val all = stringResource(R.string.all)

    val cleanContains = contains.trim().takeIf(String::isNotBlank)
    val cleanAi = aiCondition.trim().takeIf(String::isNotBlank)
    val containsValid = cleanContains == null || validConditionText(cleanContains, 60) != null
    val aiValid = cleanAi == null || validConditionText(cleanAi, 80) != null
    val channels = remember(identity, records, original.channel, original.channelName) {
        observedChannelsFor(identity, records, original.channel, original.channelName)
    }

    Editor(R.string.rule, close, order.toIntOrNull() != null && containsValid && aiValid, save = {
        // A user edit of a learned rule becomes a manual rule and keeps its ID and pause state.
        save(
            original.copy(
                app = identity,
                category = category,
                action = action,
                order = order.toInt(),
                contains = cleanContains,
                channel = channel,
                channelName = channel?.let { ch -> channels.firstOrNull { it.first == ch }?.second ?: channelName },
                aiCondition = cleanAi,
                pinned = pinned,
                learned = false,
                model = null,
            ),
        )
    }) {
        Choice(stringResource(R.string.app), identity?.let { appName(it, config.managed.count { c -> c.pkg == it.pkg } > 1) } ?: all,
            listOf(null to all) + config.managed.sortedBy(AppIdentity::key).map {
                it to appName(it, config.managed.count { c -> c.pkg == it.pkg } > 1)
            }) {
            if (identity != it) {
                identity = it
                channel = null
                channelName = null
            }
        }
        Choice(stringResource(R.string.category), config.categories.find { it.id == category }?.name ?: all,
            listOf(null to all) + config.categories.map { it.id to it.name }) { category = it }
        if (channels.isNotEmpty() || channel != null) {
            Choice(
                stringResource(R.string.channel_field),
                formatChannelDisplay(channel, channelName) ?: all,
                listOf((null to null) to all) + channels.map { (id, name) -> (id to name) to (formatChannelDisplay(id, name) ?: id) },
            ) { (id, name) ->
                channel = id
                channelName = name
            }
        }
        Field(R.string.contains, contains) { contains = it }
        Field(R.string.ai_condition_field, aiCondition) { aiCondition = it }
        Field(R.string.order, order) { order = it }
        ActionChoice(action) { action = it }
        Toggle(stringResource(R.string.pinned), pinned) { pinned = it }

        if (records.isNotEmpty() && containsValid) {
            val previewRule = Rule(
                id = original.id,
                app = identity,
                category = category,
                action = action,
                learned = false,
                order = 0,
                contains = cleanContains,
                channel = channel,
                aiCondition = cleanAi,
            )
            val detMatches = remember(records, identity, category, channel, cleanContains) {
                records.take(100).filter {
                    previewRule.matchesDeterministic(it.app, it.displayCategory, it.searchableFields, it.channel)
                }
            }
            ArchiveConditionPreview(
                app = app,
                deterministicMatches = detMatches,
                aiCondition = cleanAi?.takeIf { aiValid },
                scopeKey = listOf(identity?.key, category, channel, cleanContains, cleanAi),
            )
        }
    }
}

@Composable
private fun ArchiveConditionPreview(
    app: SoricheApp?,
    deterministicMatches: List<Snapshot>,
    aiCondition: String?,
    scopeKey: Any,
) {
    val scope = rememberCoroutineScope()
    var testing by remember(scopeKey) { mutableStateOf(false) }
    var aiTestedTotal by remember(scopeKey) { mutableStateOf<Int?>(null) }
    var aiMatches by remember(scopeKey) { mutableStateOf<List<Snapshot>?>(null) }
    var aiError by remember(scopeKey) { mutableStateOf<Int?>(null) }

    Text(stringResource(R.string.preview, deterministicMatches.size), style = MaterialTheme.typography.labelMedium)
    if (aiCondition == null) {
        deterministicMatches.take(5).forEach {
            Text("${it.appLabel} · ${it.title.ifBlank { it.body.take(60) }}", style = MaterialTheme.typography.bodySmall)
        }
    } else if (app != null && deterministicMatches.isNotEmpty()) {
        val sampleBatch = remember(deterministicMatches) { deterministicMatches.take(20) }
        OutlinedButton(
            enabled = !testing,
            onClick = {
                testing = true
                aiError = null
                scope.launch {
                    try {
                        val (_, scores) = app.models.scoreCondition(sampleBatch.map { it.classificationPremise }, aiCondition)
                        aiTestedTotal = sampleBatch.size
                        aiMatches = sampleBatch.indices
                            .filter { it < scores.size && scores[it] >= AI_CONDITION_MIN_SCORE }
                            .map { sampleBatch[it] }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        aiError = DecisionIssue.from(e).label
                    } finally {
                        testing = false
                    }
                }
            },
        ) {
            Text(stringResource(if (testing) R.string.testing_ai_condition else R.string.test_ai_condition))
        }
        aiError?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        val resolvedMatches = aiMatches
        val testedCount = aiTestedTotal
        if (resolvedMatches != null && testedCount != null) {
            Text(stringResource(R.string.ai_preview_matches, resolvedMatches.size, testedCount),
                style = MaterialTheme.typography.labelMedium)
            resolvedMatches.take(5).forEach {
                Text("${it.appLabel} · ${it.title.ifBlank { it.body.take(60) }}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun HistoryPanel(
    app: SoricheApp,
    currentConfig: Configuration,
    versions: List<RuleVersion>,
    mutate: Mutate,
) {
    val context = LocalContext.current
    val parsedVersions = remember(versions) { versions.map { it to Configuration.read(it.configuration) } }
    Form {
        if (parsedVersions.isEmpty()) Text(stringResource(R.string.history_empty))
        parsedVersions.forEachIndexed { index, (version, config) ->
            val previous = parsedVersions.getOrNull(index + 1)?.second
            val versionEvidence = remember(version.evidence) { VersionEvidence.parse(version.evidence) }
            val newLabels = remember(config.categories, context) {
                config.categories.map { it.localizedDefaults(context) }.associateBy { it.id }
            }
            val oldLabels = remember(previous?.categories, context) {
                previous?.categories.orEmpty().map { it.localizedDefaults(context) }.associateBy { it.id }
            }
            val border = if (version.unread) BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                else CardDefaults.outlinedCardBorder()
            OutlinedCard(Modifier.fillMaxWidth(), border = border) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val header = if (version.affected > 0) stringResource(R.string.version, version.version, version.affected)
                            else stringResource(R.string.version_plain, version.version)
                        Text(header, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (version.unread) {
                            Text(
                                stringResource(R.string.new_update),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(version.time)),
                        style = MaterialTheme.typography.bodySmall)
                    Text(if (version.reason == "BASELINE") stringResource(R.string.baseline) else version.reason)
                    if (previous != null) {
                        val changes = remember(previous, config, version.affected) {
                            diffConfiguration(previous, config, learnedRemoval = version.affected > 0)
                        }
                        changes.forEach { change ->
                            HistoryChangeItem(
                                change = change,
                                versionEvidence = versionEvidence,
                                managed = currentConfig.managed,
                                oldLabels = oldLabels,
                                newLabels = newLabels,
                            )
                        }
                    }
                    Row {
                        TextButton(onClick = { mutate { app.rollback(version.version) } }) { Text(stringResource(R.string.restore)) }
                        if (version.unread) TextButton(onClick = { mutate { app.dao.markRead(version.version) } }) {
                            Text(stringResource(R.string.seen))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryChangeItem(
    change: ConfigChange,
    versionEvidence: VersionEvidence?,
    managed: Set<AppIdentity>,
    oldLabels: Map<String, Category>,
    newLabels: Map<String, Category>,
) {
    val all = stringResource(R.string.all)
    val none = stringResource(R.string.none)
    val on = stringResource(R.string.on)
    val off = stringResource(R.string.off)

    @Composable
    fun formatApp(identity: AppIdentity?): String = identity?.let {
        appName(it, managed.count { candidate -> candidate.pkg == it.pkg } > 1 || it.profile != 0L)
    } ?: all

    @Composable
    fun formatRuleTarget(rule: Rule, labels: Map<String, Category>): String = buildList {
        add(formatApp(rule.app))
        rule.category?.let { id -> add(stringResource(R.string.rule_category_condition, labels[id]?.name ?: id)) }
            ?: add(stringResource(R.string.rule_all_categories))
        formatChannelDisplay(rule.channel, rule.channelName)?.let {
            add(stringResource(R.string.rule_channel_condition, it))
        }
        rule.contains?.let { add(stringResource(R.string.rule_keyword_condition, it)) }
        rule.aiCondition?.let { add(stringResource(R.string.rule_ai_condition, it)) }
    }.joinToString(" · ")

    @Composable
    fun formatClassificationTarget(rule: ClassificationRule): String = buildList {
        add(formatApp(rule.app))
        formatChannelDisplay(rule.channel, rule.channelName)?.let {
            add(stringResource(R.string.rule_channel_condition, it))
        }
        rule.contains?.let { add(stringResource(R.string.rule_keyword_condition, it)) }
        rule.aiCondition?.let { add(stringResource(R.string.rule_ai_condition, it)) }
    }.joinToString(" · ")

    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        when (change) {
            is ConfigChange.RuleAdded -> {
                val rule = change.rule
                Text(
                    stringResource(if (rule.learned) R.string.change_learned_added else R.string.change_manual_added),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(formatRuleTarget(rule, newLabels))
                Text(stringResource(R.string.diff_action_single, stringResource(rule.action.label)))
                if (!rule.learned) {
                    val extras = listOfNotNull(
                        stringResource(R.string.rule_order_value, rule.order),
                        if (rule.pinned) stringResource(R.string.pinned) else null,
                    ).joinToString(" · ")
                    Text(extras, style = MaterialTheme.typography.bodySmall)
                }
                if (rule.learned) {
                    val ev = versionEvidence ?: if (rule.evidenceCount != null && rule.dismissedCount != null && rule.openedCount != null) {
                        VersionEvidence(rule.evidenceCount, rule.dismissedCount, rule.openedCount)
                    } else null
                    Text(
                        if (ev != null) stringResource(R.string.learning_evidence, ev.count, ev.dismissed, ev.opened)
                        else stringResource(R.string.learning_evidence_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    rule.model?.let { Text(stringResource(R.string.diff_model_single, it), style = MaterialTheme.typography.labelSmall) }
                }
            }
            is ConfigChange.RuleUpdated -> {
                val after = change.after
                val isModelOnly = after.learned && change.changes.size == 1 && change.changes.single() is RuleFieldChange.ModelChanged
                val heading = when {
                    isModelOnly -> R.string.change_learned_model_updated
                    after.learned -> R.string.change_learned_updated
                    else -> R.string.change_manual_updated
                }
                Text(stringResource(heading), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(formatRuleTarget(after, newLabels))
                if (isModelOnly) {
                    Text(stringResource(R.string.diff_action_single, stringResource(after.action.label)))
                }
                change.changes.forEach { field ->
                    when (field) {
                        is RuleFieldChange.ActionChanged -> Text(stringResource(
                            R.string.diff_action, stringResource(field.before.label), stringResource(field.after.label),
                        ))
                        is RuleFieldChange.ModelChanged -> Text(
                            stringResource(R.string.diff_model, field.before ?: none, field.after ?: none),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        is RuleFieldChange.SourceChanged -> Text(stringResource(
                            R.string.diff_source,
                            stringResource(if (field.beforeLearned) R.string.rule_type_learned else R.string.rule_type_manual),
                            stringResource(if (field.afterLearned) R.string.rule_type_learned else R.string.rule_type_manual),
                        ))
                        is RuleFieldChange.AppChanged -> Text(stringResource(
                            R.string.diff_app, formatApp(field.before), formatApp(field.after),
                        ))
                        is RuleFieldChange.CategoryChanged -> Text(stringResource(
                            R.string.diff_category,
                            field.before?.let { oldLabels[it]?.name ?: it } ?: all,
                            field.after?.let { newLabels[it]?.name ?: it } ?: all,
                        ))
                        is RuleFieldChange.ChannelChanged -> Text(stringResource(
                            R.string.diff_channel, field.before ?: all, field.after ?: all,
                        ))
                        is RuleFieldChange.ContainsChanged -> Text(stringResource(
                            R.string.diff_contains, field.before ?: none, field.after ?: none,
                        ))
                        is RuleFieldChange.AiConditionChanged -> Text(stringResource(
                            R.string.diff_ai_condition, field.before ?: none, field.after ?: none,
                        ))
                        is RuleFieldChange.OrderChanged -> Text(stringResource(R.string.diff_order, field.before, field.after))
                        is RuleFieldChange.PinnedChanged -> Text(stringResource(
                            R.string.diff_pinned, if (field.before) on else off, if (field.after) on else off,
                        ))
                    }
                }
                if (after.learned) {
                    val ev = versionEvidence ?: if (after.evidenceCount != null && after.dismissedCount != null && after.openedCount != null) {
                        VersionEvidence(after.evidenceCount, after.dismissedCount, after.openedCount)
                    } else null
                    if (ev != null) {
                        Text(stringResource(R.string.learning_evidence, ev.count, ev.dismissed, ev.opened),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            is ConfigChange.RuleRemoved -> {
                val rule = change.rule
                val heading = when {
                    change.matchedDefaultAction != null -> R.string.change_learned_removed_default
                    rule.learned -> R.string.change_learned_removed
                    else -> R.string.change_manual_removed
                }
                Text(stringResource(heading), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(formatRuleTarget(rule, oldLabels))
                Text(
                    if (change.matchedDefaultAction != null) stringResource(
                        R.string.diff_default_matched,
                        stringResource(rule.action.label),
                        stringResource(change.matchedDefaultAction.label),
                    ) else stringResource(R.string.diff_previous_action, stringResource(rule.action.label)),
                )
                if (rule.learned && versionEvidence != null) {
                    Text(
                        stringResource(R.string.learning_evidence, versionEvidence.count, versionEvidence.dismissed, versionEvidence.opened),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            is ConfigChange.ClassificationRuleAdded -> {
                val rule = change.rule
                val catName = newLabels[rule.category]?.name ?: rule.category
                Text(
                    stringResource(if (rule.learned) R.string.change_cls_learned_added else R.string.change_cls_manual_added),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(formatClassificationTarget(rule))
                Text(stringResource(R.string.classification_rule_target, catName))
                if (rule.learned) {
                    val count = versionEvidence?.count ?: rule.evidenceCount
                    if (count != null) {
                        Text(stringResource(R.string.classification_evidence, count), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            is ConfigChange.ClassificationRuleUpdated -> {
                val after = change.after
                Text(
                    stringResource(if (after.learned) R.string.change_cls_learned_updated else R.string.change_cls_manual_updated),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(formatClassificationTarget(after))
                change.changes.forEach { field ->
                    when (field) {
                        is ClassificationFieldChange.TargetCategoryChanged -> Text(stringResource(
                            R.string.diff_target_category,
                            oldLabels[field.before]?.name ?: field.before,
                            newLabels[field.after]?.name ?: field.after,
                        ))
                        is ClassificationFieldChange.ModelChanged -> Text(
                            stringResource(R.string.diff_model, field.before ?: none, field.after ?: none),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        is ClassificationFieldChange.SourceChanged -> Text(stringResource(
                            R.string.diff_source,
                            stringResource(if (field.beforeLearned) R.string.rule_type_learned else R.string.rule_type_manual),
                            stringResource(if (field.afterLearned) R.string.rule_type_learned else R.string.rule_type_manual),
                        ))
                        is ClassificationFieldChange.AppChanged -> Text(stringResource(
                            R.string.diff_app, formatApp(field.before), formatApp(field.after),
                        ))
                        is ClassificationFieldChange.ChannelChanged -> Text(stringResource(
                            R.string.diff_channel, field.before ?: all, field.after ?: all,
                        ))
                        is ClassificationFieldChange.ContainsChanged -> Text(stringResource(
                            R.string.diff_contains, field.before ?: none, field.after ?: none,
                        ))
                        is ClassificationFieldChange.AiConditionChanged -> Text(stringResource(
                            R.string.diff_ai_condition, field.before ?: none, field.after ?: none,
                        ))
                        is ClassificationFieldChange.OrderChanged -> Text(stringResource(R.string.diff_order, field.before, field.after))
                        is ClassificationFieldChange.PinnedChanged -> Text(stringResource(
                            R.string.diff_pinned, if (field.before) on else off, if (field.after) on else off,
                        ))
                    }
                }
                if (after.learned) {
                    val count = versionEvidence?.count ?: after.evidenceCount
                    if (count != null) {
                        Text(stringResource(R.string.classification_evidence, count), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            is ConfigChange.ClassificationRuleRemoved -> {
                val rule = change.rule
                val catName = oldLabels[rule.category]?.name ?: rule.category
                Text(
                    stringResource(if (rule.learned) R.string.change_cls_learned_removed else R.string.change_cls_manual_removed),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(formatClassificationTarget(rule))
                Text(stringResource(R.string.classification_rule_target, catName))
            }
            is ConfigChange.DefaultAdded -> {
                val def = change.change
                val catName = newLabels[def.category]?.name ?: def.category
                Text(stringResource(R.string.change_default_added),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("$catName · ${stringResource(def.fromAction.label)} → ${stringResource(def.action.label)}")
                val ev = versionEvidence ?: VersionEvidence(def.count, def.dismissed, def.opened, def.supporting.sortedBy(AppIdentity::key))
                Text(stringResource(R.string.learning_evidence, ev.count, ev.dismissed, ev.opened),
                    style = MaterialTheme.typography.bodySmall)
                val supporting = ev.supporting.ifEmpty { def.supporting.sortedBy(AppIdentity::key) }
                if (supporting.isNotEmpty()) {
                    Text(stringResource(R.string.diff_supporting_apps, supporting.map { formatApp(it) }.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            is ConfigChange.DefaultUpdated -> {
                val catName = newLabels[change.after.category]?.name ?: change.after.category
                Text(stringResource(R.string.change_default_updated),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("$catName · ${stringResource(change.before.action.label)} → ${stringResource(change.after.action.label)}")
                val ev = versionEvidence ?: VersionEvidence(change.after.count, change.after.dismissed, change.after.opened,
                    change.after.supporting.sortedBy(AppIdentity::key))
                Text(stringResource(R.string.learning_evidence, ev.count, ev.dismissed, ev.opened),
                    style = MaterialTheme.typography.bodySmall)
                val supporting = ev.supporting.ifEmpty { change.after.supporting.sortedBy(AppIdentity::key) }
                if (supporting.isNotEmpty()) {
                    Text(stringResource(R.string.diff_supporting_apps, supporting.map { formatApp(it) }.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            is ConfigChange.DefaultReverted -> {
                val catName = newLabels[change.before.category]?.name ?: oldLabels[change.before.category]?.name ?: change.before.category
                Text(stringResource(R.string.change_default_reverted),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("$catName · ${stringResource(change.before.action.label)} → ${stringResource(change.currentAction.label)}")
                if (versionEvidence != null) {
                    Text(stringResource(R.string.learning_evidence, versionEvidence.count, versionEvidence.dismissed, versionEvidence.opened),
                        style = MaterialTheme.typography.bodySmall)
                    if (versionEvidence.supporting.isNotEmpty()) {
                        Text(stringResource(R.string.diff_supporting_apps, versionEvidence.supporting.map { formatApp(it) }.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            is ConfigChange.DefaultInvalidated -> {
                val catName = newLabels[change.change.category]?.name ?: change.change.category
                Text(stringResource(R.string.change_default_invalidated),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text("$catName · ${stringResource(R.string.learned_default_inactive)}")
            }
            is ConfigChange.CategoryChanged -> {
                val before = change.before?.let { oldLabels[it.id] ?: it }
                val after = change.after?.let { newLabels[it.id] ?: it }
                when {
                    before == null && after != null -> {
                        Text(stringResource(R.string.change_category_added),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text("${after.name} · ${stringResource(after.action.label)}")
                        if (after.description.isNotBlank()) Text(after.description, style = MaterialTheme.typography.bodySmall)
                    }
                    before != null && after == null -> {
                        Text(stringResource(R.string.change_category_removed),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(before.name)
                    }
                    before != null && after != null -> {
                        Text(stringResource(R.string.change_category_updated),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(after.name)
                        if (before.name != after.name) Text(stringResource(R.string.diff_name, before.name, after.name))
                        if (before.description != after.description) Text(
                            stringResource(R.string.diff_description, before.description.ifBlank { none }, after.description.ifBlank { none }),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (before.action != after.action) Text(
                            stringResource(R.string.diff_action, stringResource(before.action.label), stringResource(after.action.label)),
                        )
                    }
                }
            }
            is ConfigChange.PauseChanged -> {
                val label = when {
                    change.rule != null -> formatRuleTarget(change.rule, if (change.paused) newLabels else oldLabels)
                    change.classificationRule != null -> formatClassificationTarget(change.classificationRule)
                    change.categoryId != null -> newLabels[change.categoryId]?.name ?: oldLabels[change.categoryId]?.name ?: change.categoryId
                    else -> change.targetId
                }
                Text("$label · ${stringResource(if (change.paused) R.string.pause else R.string.resume)}")
            }
        }
    }
}

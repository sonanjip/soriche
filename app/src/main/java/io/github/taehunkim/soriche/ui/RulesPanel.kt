package io.github.taehunkim.soriche.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.*
import io.github.taehunkim.soriche.archive.RuleVersion
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable
internal fun RulesPanel(app: SoricheApp, config: Configuration, mutate: Mutate) {
    var rule by remember { mutableStateOf<Rule?>(null) }
    var category by remember { mutableStateOf<Category?>(null) }
    val reason = stringResource(R.string.edit)
    val addRule = stringResource(R.string.new_rule)
    val run by app.dao.observeRun().collectAsStateWithLifecycle(null)
    var activeModel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(config.version) {
        activeModel = runCatching { app.models.decisionModel() }.getOrNull()
        activeModel?.let { app.observeDecisionModel(it) }
    }

    Form {
        val runLabel = when (run?.status) {
            "RUNNING" -> R.string.run_running
            "APPLIED" -> R.string.run_applied
            "REJECTED" -> R.string.run_rejected
            "SUGGESTED" -> R.string.run_suggested
            "UNCHANGED" -> R.string.run_unchanged
            else -> null
        }
        if (runLabel != null) Text(stringResource(runLabel))
        run?.takeIf { it.status == "SUGGESTED" }?.proposal?.split(" / ")?.takeIf { it.size == 4 }?.let { fields ->
            val identity = runCatching { AppIdentity.parse(fields[0]) }.getOrNull()
            val category = config.categories.find { it.id == fields[1] }
            val action = runCatching { Action.valueOf(fields[2]) }.getOrNull()
            val count = fields[3].toIntOrNull()
            if (identity != null && category != null && action != null && count != null) {
                Text(stringResource(R.string.suggested_scope, appName(identity, config.managed.count { it.pkg == identity.pkg } > 1),
                    category.name, stringResource(action.label), count))
            }
        }
        config.defaultProposals.forEach { proposal ->
            val categoryName = config.categories.find { it.id == proposal.category }?.name ?: proposal.category
            Text(stringResource(R.string.default_proposal, categoryName,
                stringResource(proposal.fromAction.label), stringResource(proposal.action.label)),
                style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.learning_evidence, proposal.count, proposal.dismissed, proposal.opened))
            proposal.supporting.sortedBy { it.key }.forEach { Text(appName(it)) }
            Row {
                TextButton(onClick = { mutate { app.reviewDefault(proposal, true) } }) { Text(stringResource(R.string.apply_proposal)) }
                TextButton(onClick = { mutate { app.reviewDefault(proposal, false) } }) { Text(stringResource(R.string.reject_proposal)) }
            }
        }
        Heading(R.string.category)
        Button(onClick = { category = Category(UUID.randomUUID().toString(), "", "") }, enabled = config.categories.size < 32) {
            Text(stringResource(R.string.new_category))
        }
        config.categories.forEach { item ->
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

        Heading(R.string.manual)
        Button(onClick = { rule = Rule(UUID.randomUUID().toString(), null, null, Action.KEEP, false, config.rules.size) }) {
            Text(addRule)
        }
        listOf(false, true).forEach { learned ->
            if (learned) Heading(R.string.learned)
            config.rules.filter { it.learned == learned }.sortedBy(Rule::order).forEach { item ->
                val appLabel = item.app?.let { appName(it, config.managed.count { candidate -> candidate.pkg == it.pkg } > 1) }
                    ?: stringResource(R.string.all)
                val categoryLabel = config.categories.find { it.id == item.category }?.name ?: stringResource(R.string.all)
                Text(stringResource(R.string.rule_app_condition, appLabel))
                Text(if (item.category == null) stringResource(R.string.rule_all_categories)
                    else stringResource(R.string.rule_category_condition, categoryLabel))
                item.contains?.let { Text(stringResource(R.string.rule_keyword_condition, it)) }
                val paused = item.id in config.paused
                Text(stringResource(if (paused) R.string.paused else item.action.label))
                if (item.pinned) Text(stringResource(R.string.pinned))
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
    rule?.let { original ->
        RuleEditor(config, original, { rule = null }) { edited ->
            mutate { app.edit(reason) { it.copy(rules = it.rules.filterNot { r -> r.id == edited.id } + edited) } }
        }
    }
}

@Composable
internal fun RuleEditor(config: Configuration, original: Rule, close: () -> Unit, save: (Rule) -> Unit) {
    var identity by remember(original.id) { mutableStateOf(original.app) }
    var category by remember(original.id) { mutableStateOf(original.category) }
    var action by remember(original.id) { mutableStateOf(original.action) }
    var order by remember(original.id) { mutableStateOf(original.order.toString()) }
    var contains by remember(original.id) { mutableStateOf(original.contains.orEmpty()) }
    var pinned by remember(original.id) { mutableStateOf(original.pinned) }
    val all = stringResource(R.string.all)
    Editor(R.string.rule, close, order.toIntOrNull() != null && contains.length <= 240, save = {
        // A user edit of a learned rule becomes a manual rule and keeps its ID and pause state.
        save(original.copy(app = identity, category = category, action = action, order = order.toInt(),
            contains = contains.trim().takeIf(String::isNotBlank), pinned = pinned, learned = false))
    }) {
        Choice(stringResource(R.string.app), identity?.key ?: all, listOf(null to all) +
            config.managed.sortedBy(AppIdentity::key).map { it to it.key }) { identity = it }
        Choice(stringResource(R.string.category), config.categories.find { it.id == category }?.name ?: all,
            listOf(null to all) + config.categories.map { it.id to it.name }) { category = it }
        Field(R.string.contains, contains) { contains = it }
        Field(R.string.order, order) { order = it }
        ActionChoice(action) { action = it }
        Toggle(stringResource(R.string.pinned), pinned) { pinned = it }
    }
}

@Composable
internal fun HistoryPanel(app: SoricheApp, versions: List<RuleVersion>, mutate: Mutate) {
    Form {
        if (versions.isEmpty()) Text(stringResource(R.string.history_empty))
        versions.forEach { version ->
            Text(stringResource(R.string.version, version.version, version.affected), style = MaterialTheme.typography.titleMedium)
            Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(version.time)))
            Text(if (version.reason == "BASELINE") stringResource(R.string.baseline) else version.reason)
            val config = remember(version.configuration) { Configuration.read(version.configuration) }
            val previous = versions.firstOrNull { it.version < version.version }
                ?.let { remember(it.configuration) { Configuration.read(it.configuration) } }
            val context = LocalContext.current
            val labels = config.categories.map { it.localizedDefaults(context) }.associateBy { it.id }
            if (previous != null) {
                val oldCategories = previous.categories.associateBy { it.id }
                val newCategories = config.categories.associateBy { it.id }
                (oldCategories.keys + newCategories.keys).forEach { id ->
                    val before = oldCategories[id]
                    val after = newCategories[id]
                    if (before != after) {
                        val oldText = before?.let { "${it.name} · ${it.description} · ${stringResource(it.action.label)}" } ?: "—"
                        val newText = after?.let { "${it.name} · ${it.description} · ${stringResource(it.action.label)}" } ?: "—"
                        Text("$oldText → $newText")
                    }
                }
                (previous.paused + config.paused).filter { (it in previous.paused) != (it in config.paused) }.forEach { id ->
                    val label = (config.rules + previous.rules).firstOrNull { it.id == id }?.app?.let { appName(it) }
                        ?: config.categories.find { "category:${it.id}" == id }?.name ?: id
                    Text("$label · ${stringResource(if (id in config.paused) R.string.pause else R.string.resume)}")
                }
                (previous.defaultChanges.map { it.category } + config.defaultChanges.map { it.category }).toSet().forEach { id ->
                    val before = previous.defaultChanges.firstOrNull { it.category == id }
                    val after = config.defaultChanges.firstOrNull { it.category == id }
                    if (before != after) {
                        val name = labels[id]?.name ?: id
                        val oldAction = before?.action ?: previous.categories.find { it.id == id }?.action
                        val newAction = after?.action ?: config.categories.find { it.id == id }?.action
                        if (oldAction != null && newAction != null)
                            Text("$name · ${stringResource(oldAction.label)} → ${stringResource(newAction.label)}")
                        if (after != null) Text(stringResource(R.string.learning_evidence, after.count, after.dismissed, after.opened))
                    }
                }
                val oldRules = previous.rules.associateBy { it.id }
                val newRules = config.rules.associateBy { it.id }
                (oldRules.keys + newRules.keys).forEach { id ->
                    val before = oldRules[id]
                    val after = newRules[id]
                    if (before != after) {
                        val oldText = before?.let { r -> listOfNotNull(r.app?.let { appName(it) },
                            previous.categories.find { it.id == r.category }?.name, r.contains,
                            stringResource(r.action.label), stringResource(R.string.rule_order_value, r.order),
                            if (r.pinned) stringResource(R.string.pinned) else null, r.model).joinToString(" · ") } ?: "—"
                        val newText = after?.let { r -> listOfNotNull(r.app?.let { appName(it) },
                            labels[r.category]?.name, r.contains, stringResource(r.action.label),
                            stringResource(R.string.rule_order_value, r.order), if (r.pinned) stringResource(R.string.pinned) else null,
                            r.model).joinToString(" · ") } ?: "—"
                        Text("$oldText → $newText")
                        if (after?.evidenceCount != null && after.dismissedCount != null && after.openedCount != null)
                            Text(stringResource(R.string.learning_evidence, after.evidenceCount, after.dismissedCount, after.openedCount))
                    }
                }
            }
            Row {
                TextButton(onClick = { mutate { app.rollback(version.version) } }) { Text(stringResource(R.string.restore)) }
                if (version.unread) TextButton(onClick = { mutate { app.dao.markRead(version.version) } }) {
                    Text(stringResource(R.string.seen))
                }
            }
            HorizontalDivider()
        }
    }
}

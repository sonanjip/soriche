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

    Form {
        val runLabel = when (run?.status) {
            "RUNNING" -> R.string.run_running
            "APPLIED" -> R.string.run_applied
            "REJECTED" -> R.string.run_rejected
            "SUGGESTED" -> R.string.run_suggested
            else -> null
        }
        if (runLabel != null) Text(stringResource(runLabel))
        run?.takeIf { it.status == "SUGGESTED" }?.proposal?.takeIf(String::isNotEmpty)?.let { Text(it) }
        Heading(R.string.category)
        Button(onClick = { category = Category(UUID.randomUUID().toString(), "", "") }, enabled = config.categories.size < 32) {
            Text(stringResource(R.string.new_category))
        }
        config.categories.forEach { item ->
            Text(item.name, style = MaterialTheme.typography.titleMedium)
            Text(item.description)
            Text(stringResource(if ("category:${item.id}" in config.paused) R.string.paused else item.action.label))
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
                val applies = listOfNotNull(item.app?.let { appName(it) }, config.categories.find { it.id == item.category }?.name, item.contains)
                Text(applies.joinToString(" · ").ifBlank { stringResource(R.string.all) })
                val paused = item.id in config.paused
                Text(stringResource(if (paused) R.string.paused else item.action.label))
                if (item.pinned) Text(stringResource(R.string.pinned))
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
            config.categories.filter { previous?.categories?.contains(it) != true }.map { labels.getValue(it.id) }.forEach {
                Text("${it.name} · ${stringResource(it.action.label)}")
            }
            config.rules.filter { previous?.rules?.contains(it) != true }.forEach {
                Text(listOfNotNull(it.app?.let { a -> appName(a) }, labels[it.category]?.name,
                    stringResource(it.action.label)).joinToString(" · "))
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

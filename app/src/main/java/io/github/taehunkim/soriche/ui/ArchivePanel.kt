package io.github.taehunkim.soriche.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.*
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.settings.objects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable
internal fun ArchiveList(
    app: SoricheApp, config: Configuration, records: List<Snapshot>, openRemoved: Int = 0, select: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var source by remember { mutableStateOf<String?>(null) }
    var category by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<String?>(null) }
    // Opened from a removal summary: show exactly the removed notifications.
    LaunchedEffect(openRemoved) {
        if (openRemoved > 0) {
            query = ""
            source = null
            category = null
            outcome = "REMOVED"
        }
    }
    val all = stringResource(R.string.all)
    val apps = remember(records) { records.distinctBy { it.identity }.associate { it.identity to it.appLabel } }
    val outcomes = remember(records) { records.map { it.result }.distinct().sorted() }
    val shown = remember(records, query, source, category, outcome) {
        val term = normalized(query)
                records.filter {
            (source == null || source == it.identity) && (category == null || category == it.displayCategory) &&
                (outcome == null || outcome == it.result) && (term.isEmpty() ||
                (it.searchableFields + it.appLabel + it.app.pkg).any { field -> term in normalized(field) })
        }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Text(
                    stringResource(if (config.automatic) R.string.automatic else R.string.archive_observation_mode),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        item {
            Field(R.string.search, query) { query = it }
            Column {
                Choice(stringResource(R.string.app), apps[source] ?: all,
                    listOf(null to all) + apps.entries.map { (id, label) ->
                        id to stringResource(R.string.cohort, label, AppIdentity.parse(id).profile)
                    }) { source = it }
                Choice(stringResource(R.string.category), config.categories.find { it.id == category }?.name ?: all,
                    listOf(null to all) + config.categories.map { it.id to it.name }) { category = it }
                Choice(stringResource(R.string.outcome), outcome?.let { outcomeLabel(it) } ?: all,
                    listOf(null to all) + outcomes.map { it to outcomeLabel(it) }) { outcome = it }
            }
        }
        if (shown.isEmpty()) item { Text(stringResource(R.string.empty)) }
        items(shown, key = Snapshot::life) { row ->
            Card(onClick = { select(row.life) }, shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(row.appLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(row.title.ifBlank { row.appLabel }, style = MaterialTheme.typography.titleMedium)
                    val categoryName = config.categories.find { it.id == row.displayCategory }?.name
                    Text(
                        listOfNotNull(date(row.postedAt).takeIf { it.isNotBlank() }, categoryName).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val latest = if (row.format == "conversation") JSONArray(row.conversation).objects().lastOrNull() else null
                    Text(latest?.let { "${it.optString("sender")} · ${it.optString("text")}" } ?: row.body,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (row.format == "custom") Text(stringResource(R.string.custom), style = MaterialTheme.typography.labelMedium)
                    Asset(app, row.image, Modifier.fillMaxWidth().heightIn(max = 144.dp), row.title)
                    Progress(row)
                    OutcomeBadge(row.result)
                }
            }
        }
    }
}

@Composable
private fun OutcomeBadge(result: String) {
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (result) {
        "REMOVED" -> colors.primaryContainer to colors.onPrimaryContainer
        "AI_PENDING", "REMOVE_REQUESTED", "REMINDER_REQUESTED" -> colors.tertiaryContainer to colors.onTertiaryContainer
        else -> colors.surfaceContainerHighest to colors.onSurface
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = background, contentColor = foreground) {
        Text(
            outcomeLabel(result),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
internal fun ArchiveDetail(app: SoricheApp, config: Configuration, row: Snapshot, close: () -> Unit, mutate: Mutate) {
    var delete by remember { mutableStateOf(false) }
    var narrow by remember { mutableStateOf<Rule?>(null) }
    var similarClassification by remember { mutableStateOf<ClassificationRule?>(null) }
    var actionRefresh by remember { mutableIntStateOf(0) }
    val observations by app.dao.events(row.life).collectAsStateWithLifecycle(emptyList())
    val buttons = remember(row.buttons) { JSONArray(row.buttons).objects() }
    val messages = remember(row.conversation) { JSONArray(row.conversation).objects() }
    val connected by app.connected.collectAsStateWithLifecycle()
    val expired = stringResource(R.string.action_expired)
    val blocked = stringResource(R.string.notification_blocked)
    val unavailable = stringResource(R.string.app_unavailable)
    val narrowReason = stringResource(R.string.narrow_rule)
    val editReason = stringResource(R.string.edit)
    Form {
        TextButton(onClick = close) { Text(stringResource(R.string.back)) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Asset(app, row.icon, Modifier.size(40.dp), null)
            Column {
                Text(stringResource(R.string.cohort, row.appLabel, row.app.profile), style = MaterialTheme.typography.titleMedium)
                Text(date(row.postedAt))
                formatChannelDisplay(row.channel, row.channelName)?.let { Text(it) }
            }
        }
        Text(row.title, style = MaterialTheme.typography.headlineSmall)
        Heading(R.string.outcome)
        OutcomeBadge(row.result)
        if (row.aiPending && row.result != "AI_PENDING") Text(stringResource(R.string.ai_pending))
        if (row.body.isNotBlank()) Text(row.body)
        if (row.format == "custom") Text(stringResource(R.string.custom))
        Progress(row)
        Asset(app, row.image, Modifier.fillMaxWidth().heightIn(max = 420.dp), row.title)
        messages.forEach { message ->
            ElevatedCard {
                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                    Text(listOf(message.optString("sender"), date(message.optLong("time"))).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium)
                    Text(message.getString("text"))
                }
            }
        }
        if (row.assetsIncomplete) Text(stringResource(R.string.asset_missing))
        if (!row.observedFromPost) Text(stringResource(R.string.observation_gap))
        val categoryLabel = config.categories.find { it.id == row.displayCategory }?.name
            ?: stringResource(R.string.classification_unassigned)
        Text(stringResource(R.string.classification_label, categoryLabel))
        if (row.correctedCategory != null) Text(stringResource(R.string.classification_manual))
        if (config.categories.isNotEmpty()) {
            Choice(stringResource(R.string.classification_change), categoryLabel,
                config.categories.map { it.id to it.name }) { id ->
                if (id != row.displayCategory) mutate { app.correctCategory(row.life, row.revision, id) }
            }
        }
        if (row.correctedCategory != null) {
            Row {
                TextButton(onClick = {
                    mutate { app.correctCategory(row.life, row.revision, null) }
                }) { Text(stringResource(R.string.classification_restore)) }
                TextButton(onClick = {
                    val suggestedPhrase = validConditionText(row.title.take(60), 60)
                    similarClassification = ClassificationRule(
                        id = UUID.randomUUID().toString(),
                        app = row.app,
                        category = row.correctedCategory,
                        learned = false,
                        order = config.classificationRules.size,
                        channel = row.channel,
                        channelName = row.channelName,
                        contains = if (row.channel == null) suggestedPhrase else null,
                    )
                }) { Text(stringResource(R.string.add_similar_classification_rule)) }
            }
        }
        row.exceptionId?.let { id ->
            val reason = if (id.startsWith("app:")) row.appLabel else config.keywords.find { "keyword:${it.id}" == id }?.text ?: id
            Text("${stringResource(R.string.exception)} · $reason")
        }
        row.classificationRule?.let { clsId ->
            val clsSummary = config.classificationRules.find { it.id == clsId }?.let { cls ->
                listOfNotNull(
                    cls.app?.let { a -> appName(a) },
                    formatChannelDisplay(cls.channel, cls.channelName),
                    cls.contains,
                    cls.aiCondition,
                ).joinToString(" · ").ifBlank { stringResource(R.string.all) }
            } ?: clsId
            Text("${stringResource(R.string.classification_rule_label)} · $clsSummary")
        }
        row.rule?.let {
            val name = if (it.startsWith("category:")) stringResource(R.string.category)
            else config.rules.find { rule -> rule.id == it }?.let { rule ->
                listOfNotNull(
                    rule.app?.let { a -> appName(a) },
                    formatChannelDisplay(rule.channel, rule.channelName),
                    rule.contains,
                    rule.aiCondition,
                    config.categories.find { c -> c.id == rule.category }?.name,
                ).joinToString(" · ").ifBlank { stringResource(R.string.all) }
            } ?: it
            Text("${stringResource(R.string.rule)} · $name")
        }
        row.model?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        if (row.feedback) Text(stringResource(R.string.corrected))
        if (row.result == "REMOVED" && !row.feedback) {
            Button(onClick = { mutate { app.feedback(row.life) } }) { Text(stringResource(R.string.incorrect)) }
        }
        if (row.feedback) TextButton(onClick = {
            narrow = Rule(UUID.randomUUID().toString(), row.app, row.category, Action.KEEP, false, 0,
                contains = row.title.take(60).let { validConditionText(it, 60) } ?: row.body.take(60).let { validConditionText(it, 60) },
                channel = row.channel, channelName = row.channelName)
        }) { Text(stringResource(R.string.narrow_rule)) }

        Heading(R.string.show_actions)
        val open = stringResource(R.string.open_original)
        val available = remember(row.revision, connected, actionRefresh) {
            if (!connected) emptyList() else (0..buttons.size).map { app.actions.get(row.life, row.revision, it) }
        }
        (listOf(open) + buttons.map { it.optString("title") }).forEachIndexed { index, label ->
            if (label.isNotBlank()) OutlinedButton(enabled = available.getOrNull(index) != null, onClick = {
                mutate { app.opened(row.life) }
                if (runCatching { checkNotNull(app.actions.get(row.life, row.revision, index)).send() }.isFailure) {
                    app.actions.forget(row.life)
                    app.notice.value = expired
                    actionRefresh++
                }
            }) { Text(label) }
        }
        if (available.none { it != null }) Text(expired)
        OutlinedButton(onClick = {
            mutate { app.opened(row.life) }
            if (!app.openSource(row.app)) app.notice.value = unavailable
        }) { Text(stringResource(R.string.open_app)) }
        OutlinedButton(onClick = { if (!app.reminder(row, true)) app.notice.value = blocked }) {
            Text(stringResource(R.string.replay))
        }
        TextButton(onClick = { delete = true }) { Text(stringResource(R.string.delete)) }
        observations.forEach { event ->
            Text("${date(event.at)} · ${stringResource(eventLabel(event.kind))}")
            event.reason?.let { Text(stringResource(R.string.system_reason, it), style = MaterialTheme.typography.labelSmall) }
        }
    }
    if (delete) Confirm(R.string.archive_delete, { delete = false }) { mutate { app.delete(row.life); close() } }
    narrow?.let { rule ->
        RuleEditor(config, rule, { narrow = null }, app = app, records = listOf(row)) { saved ->
            mutate { app.edit(narrowReason) { it.copy(rules = it.rules + saved.copy(action = Action.KEEP)) } }
        }
    }
    similarClassification?.let { clsRule ->
        ClassificationRuleEditor(config, clsRule, { similarClassification = null }, app = app, records = listOf(row)) { saved ->
            mutate {
                app.edit(editReason) {
                    it.copy(classificationRules = it.classificationRules.filterNot { r -> r.id == saved.id } + saved)
                }
            }
        }
    }
}

@Composable
private fun Progress(row: Snapshot) {
    if (row.indeterminate) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.updating))
    } else if (row.progress != null && row.progressMax > 0) {
        LinearProgressIndicator(progress = { (row.progress.toFloat() / row.progressMax).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.progress, row.progress, row.progressMax))
    }
}

@Composable
private fun Asset(app: SoricheApp, id: String?, modifier: Modifier, description: String?) {
    if (id == null) return
    val image by produceState<ImageBitmap?>(null, id) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(app.assets.file(id).path)?.asImageBitmap() }
    }
    image?.let { Image(it, description, modifier, contentScale = ContentScale.Fit) }
}

@Composable
private fun outcomeLabel(result: String): String = when (result) {
    "OBSERVED_KEEP", "OBSERVED_REMOVE", "OBSERVED_REMIND" ->
        stringResource(R.string.observed, stringResource(Action.valueOf(result.removePrefix("OBSERVED_")).label))
    else -> stringResource(when (result) {
        "AI_PENDING" -> R.string.ai_pending
        "AI_CLASSIFIED" -> R.string.ai_classified
        "ASSET_ERROR" -> R.string.asset_missing
        "SYSTEM_PROTECTED" -> R.string.system_protected
        "EXCEPTION" -> R.string.exception
        "UNCERTAIN" -> R.string.uncertain
        "KEPT" -> R.string.kept
        "KEPT_FROM_CORRECTION" -> R.string.classification_match_kept
        "REMOVED" -> R.string.removed
        "REMINDED" -> R.string.reminded
        "REMINDER_BLOCKED" -> R.string.reminder_blocked
        "REMINDER_REQUESTED" -> R.string.archive_reminder_pending
        "REMOVE_REQUESTED" -> R.string.remove_pending
        "REMOVAL_NOT_CONFIRMED" -> R.string.remove_failed
        else -> DecisionIssue.entries.firstOrNull { it.name == result }?.label ?: R.string.archived
    })
}

private fun eventLabel(kind: String) = when (kind) {
    "CLICK_REMOVED" -> R.string.event_click
    "USER_DISMISSED" -> R.string.event_dismiss
    "USER_DISMISSED_ALL" -> R.string.event_all
    "SOURCE_CANCELLED" -> R.string.event_source
    "SELF_DISMISSED" -> R.string.event_self
    "GROUP_CHANGE" -> R.string.event_group
    "ARCHIVE_OPENED" -> R.string.event_open
    "FALSE_POSITIVE" -> R.string.event_feedback
    "CLASSIFICATION_CORRECTED" -> R.string.event_classification_corrected
    "CLASSIFICATION_RESTORED" -> R.string.event_classification_restored
    else -> R.string.event_other
}

private fun date(at: Long) = if (at == 0L) "" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))

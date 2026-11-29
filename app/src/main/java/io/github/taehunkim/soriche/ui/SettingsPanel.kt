package io.github.taehunkim.soriche.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.taehunkim.ondolsaem.sdk.OndolSaem
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.*
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID

@Composable
internal fun SettingsPanel(
    app: SoricheApp, config: Configuration, records: List<Snapshot>, connected: Boolean, locked: Boolean,
    canRead: Boolean, access: () -> Unit, notifications: () -> Unit, host: () -> Unit,
    lock: (Boolean) -> Unit, mutate: Mutate,
) {
    val installed by produceState(emptyList<ListedApp>()) { value = withContext(Dispatchers.IO) { app.launchableApps() } }
    val known = (installed + (config.managed + config.exceptionApps.keys).map { ListedApp(it, it.pkg) })
        .distinctBy { it.identity }
    val managed = known.filter { it.identity in config.managed }
    var hostStatus by remember { mutableIntStateOf(R.string.host_no) }
    var keyword by remember { mutableStateOf<Keyword?>(null) }
    var adding by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }

    Form {
        Text(stringResource(if (connected) R.string.access_yes else R.string.access_no))
        Button(onClick = access) { Text(stringResource(R.string.access)) }
        OutlinedButton(onClick = notifications) { Text(stringResource(R.string.permission)) }
        Heading(R.string.host)
        Text(stringResource(hostStatus))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = host) { Text(stringResource(R.string.host)) }
            TextButton(onClick = {
                mutate {
                    hostStatus = try {
                        withTimeout(8_000) {
                            val decision = app.client.activeModel(OndolSaem.Categories.DECISION)
                            val llm = app.client.activeModel(OndolSaem.Categories.LLM)
                            if (decision?.ready == true && llm?.ready == true) R.string.host_yes else R.string.host_no
                        }
                    } catch (_: TimeoutCancellationException) { R.string.host_no }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { R.string.host_no }
                }
            }) { Text(stringResource(R.string.host_check)) }
        }
        Toggle(stringResource(R.string.collecting), config.collecting) { v -> mutate { app.edit { it.copy(collecting = v) } } }
        Toggle(stringResource(R.string.automatic), config.automatic) { v -> mutate { app.edit { it.copy(automatic = v) } } }
        Text(stringResource(if (config.automatic) R.string.automatic_help else R.string.observe))
        Toggle(stringResource(R.string.learning), config.learning) { v -> mutate { app.edit { it.copy(learning = v) } } }
        Toggle(stringResource(R.string.lock), locked, lock)
        Choice(stringResource(R.string.retention), stringResource(R.string.days, config.retentionDays),
            listOf(1, 7, 30).map { it to stringResource(R.string.days, it) }) { days ->
            mutate { app.edit { it.copy(retentionDays = days) } }
        }
        OutlinedButton(onClick = { clear = true }, enabled = canRead) { Text(stringResource(R.string.clear)) }

        Heading(R.string.managed)
        AppPicker(known, config.managed) { id, checked ->
            mutate { app.edit { it.copy(managed = if (checked) it.managed + id else it.managed - id) } }
        }
        Heading(R.string.exception_apps)
        Text(stringResource(R.string.exception_help))
        Choice(stringResource(R.string.add), stringResource(R.string.app),
            managed.filter { it.identity !in config.exceptionApps }.map { it.identity to it.label }) { id ->
            mutate { app.edit { it.copy(exceptionApps = it.exceptionApps + (id to true)) } }
        }
        known.filter { it.identity in config.exceptionApps }.forEach { item ->
            Toggle(stringResource(R.string.cohort, item.label, item.identity.profile), config.exceptionApps[item.identity] == true) { enabled ->
                mutate { app.edit { it.copy(exceptionApps = it.exceptionApps + (item.identity to enabled)) } }
            }
            TextButton(onClick = { mutate { app.edit { it.copy(exceptionApps = it.exceptionApps - item.identity) } } }) {
                Text(stringResource(R.string.delete))
            }
        }

        Heading(R.string.exceptions)
        Button(onClick = { adding = true }) { Text(stringResource(R.string.new_keyword)) }
        config.keywords.forEach { kw ->
            HorizontalDivider()
            Text(kw.text)
            Text(kw.apps?.joinToString { id -> known.firstOrNull { it.identity == id }?.label ?: id.pkg }
                ?: stringResource(R.string.scope_all))
            Toggle(stringResource(R.string.enabled), kw.enabled) { value ->
                mutate { app.edit { latest -> latest.copy(keywords = latest.keywords.map { if (it.id == kw.id) it.copy(enabled = value) else it }) } }
            }
            Row {
                TextButton(onClick = { keyword = kw }) { Text(stringResource(R.string.edit)) }
                TextButton(onClick = { mutate { app.edit { it.copy(keywords = it.keywords.filterNot { item -> item.id == kw.id }) } } }) {
                    Text(stringResource(R.string.delete))
                }
            }
        }
    }
    if (clear) Confirm(R.string.clear_confirm, { clear = false }) { mutate { app.clear() } }
    if (adding || keyword != null) {
        val original = keyword
        KeywordEditor(original, managed, records, { adding = false; keyword = null }) { edited ->
            mutate { app.edit { it.copy(keywords = if (original == null) it.keywords + edited else
                it.keywords.map { item -> if (item.id == edited.id) edited else item }) } }
        }
    }
}

@Composable
internal fun AppPicker(options: List<ListedApp>, selected: Set<AppIdentity>, change: (AppIdentity, Boolean) -> Unit) {
    var filter by remember { mutableStateOf("") }
    if (options.isEmpty()) Text(stringResource(R.string.no_apps))
    else Field(R.string.app, filter) { filter = it }
    options.filter { normalized(filter) in normalized(it.label + " " + it.identity.pkg) }.forEach { item ->
        Toggle(stringResource(R.string.cohort, item.label, item.identity.profile), item.identity in selected) { change(item.identity, it) }
    }
}

@Composable
private fun KeywordEditor(original: Keyword?, apps: List<ListedApp>, records: List<Snapshot>,
                          close: () -> Unit, save: (Keyword) -> Unit) {
    var text by remember { mutableStateOf(original?.text.orEmpty()) }
    var all by remember { mutableStateOf(original?.apps == null) }
    var scope by remember { mutableStateOf(original?.apps.orEmpty()) }
    val id = remember { original?.id ?: UUID.randomUUID().toString() }
    val keyword = Keyword(id, text.trim(), if (all) null else scope, original?.enabled ?: true)
    val matches = records.take(100).filter { keyword.copy(enabled = true).matches(it.app, it.fields) }
    Editor(if (original != null) R.string.edit else R.string.new_keyword, close,
        normalized(text).isNotEmpty() && text.length <= 240 && (all || scope.isNotEmpty()), { save(keyword) }) {
        Field(R.string.keyword, text) { text = it }
        Toggle(stringResource(R.string.scope_all), all) { all = it }
        if (!all) AppPicker(apps, scope) { app, enabled -> scope = if (enabled) scope + app else scope - app }
        Text(stringResource(R.string.preview, matches.size))
        matches.take(5).forEach { Text("${it.appLabel} · ${it.title}") }
    }
}

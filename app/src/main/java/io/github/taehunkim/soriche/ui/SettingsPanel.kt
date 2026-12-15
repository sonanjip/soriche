package io.github.taehunkim.soriche.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.*
import io.github.taehunkim.soriche.learning.ManualWork
import io.github.taehunkim.soriche.settings.Configuration
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The settings, grouped into sub tabs like Nunsori's: connection, cleanup, learning and archive. */
@Composable
internal fun SettingsPanel(
    app: SoricheApp, config: Configuration, connected: Boolean, locked: Boolean,
    canRead: Boolean, tab: Int, onTab: (Int) -> Unit,
    access: () -> Unit, notifications: () -> Unit, host: () -> Unit,
    setup: () -> Unit, manageApps: () -> Unit, exceptions: () -> Unit, failures: () -> Unit, runs: () -> Unit,
    lock: (Boolean) -> Unit, mutate: Mutate,
) {
    val tabs = listOf(R.string.settings_tab_connection, R.string.settings_tab_cleanup,
        R.string.settings_tab_learning, R.string.settings_tab_archive)
    Column {
        PrimaryTabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { i, label ->
                Tab(selected = tab == i, onClick = { onTab(i) }, text = { Text(stringResource(label), maxLines = 1) })
            }
        }
        // one scroll state per tab, so switching back keeps the position
        key(tab) {
            Form {
                Spacer(Modifier.height(4.dp))
                when (tab) {
                    0 -> ConnectionTab(app, connected, access, notifications, host, setup, mutate)
                    1 -> CleanupTab(app, config, manageApps, exceptions, mutate)
                    2 -> LearningTab(app, config, failures, runs, mutate)
                    else -> ArchiveTab(app, config, locked, canRead, lock, mutate)
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.ConnectionTab(
    app: SoricheApp, connected: Boolean, access: () -> Unit, notifications: () -> Unit,
    host: () -> Unit, setup: () -> Unit, mutate: Mutate,
) {
    Text(stringResource(if (connected) R.string.access_yes else R.string.access_no))
    Button(onClick = access) { Text(stringResource(R.string.access)) }
    OutlinedButton(onClick = notifications) { Text(stringResource(R.string.permission)) }
    HostSetup(app, host, mutate)
    BatterySetup()
    TextButton(onClick = setup) { Text(stringResource(R.string.setup_title)) }
}

@Composable
private fun ColumnScope.CleanupTab(
    app: SoricheApp, config: Configuration, manageApps: () -> Unit, exceptions: () -> Unit, mutate: Mutate,
) {
    OutlinedButton(onClick = manageApps) { Text(stringResource(R.string.managed)) }
    OutlinedButton(onClick = exceptions) { Text(stringResource(R.string.exceptions)) }
    HorizontalDivider()
    Toggle(stringResource(R.string.collecting), config.collecting) { v -> mutate { app.edit { it.copy(collecting = v) } } }
    Toggle(stringResource(R.string.automatic), config.automatic) { v -> mutate { app.edit { it.copy(automatic = v) } } }
    Text(stringResource(if (config.automatic) R.string.automatic_help else R.string.observe))
    Toggle(stringResource(R.string.digest), config.digest) { v -> mutate { app.edit { it.copy(digest = v) } } }
    Text(stringResource(R.string.digest_help))
    if (config.digest) {
        Choice(stringResource(R.string.digest_count_label), pluralStringResource(R.plurals.digest_count, config.digestCount, config.digestCount),
            listOf(5, 10, 20, 50).map { it to pluralStringResource(R.plurals.digest_count, it, it) }) { n ->
            mutate { app.edit { it.copy(digestCount = n) } }
        }
        Choice(stringResource(R.string.digest_hours_label), pluralStringResource(R.plurals.digest_hours, config.digestHours, config.digestHours),
            listOf(1, 3, 6, 12, 24).map { it to pluralStringResource(R.plurals.digest_hours, it, it) }) { h ->
            mutate { app.edit { it.copy(digestHours = h) } }
        }
    }
    Toggle(stringResource(R.string.defer_classification), config.deferClassification) { v ->
        mutate { app.edit { it.copy(deferClassification = v) } }
    }
    Text(stringResource(R.string.defer_classification_help))
    ClassifyNow(app)
}

/** Work started with [ManualWork] is running (or queued). */
@Composable
private fun rememberWorkRunning(name: String): Boolean {
    val context = LocalContext.current
    val infos by androidx.work.WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(name)
        .collectAsStateWithLifecycle(emptyList())
    return infos.any { !it.state.isFinished }
}

@Composable
private fun ColumnScope.ClassifyNow(app: SoricheApp) {
    val context = LocalContext.current
    val pending by app.dao.observePending().collectAsStateWithLifecycle(0)
    val running = rememberWorkRunning(ManualWork.CLASSIFY)
    Button(onClick = { ManualWork.classify(context) }, enabled = !running && pending > 0) {
        Text(stringResource(when {
            running -> R.string.classify_now_running
            pending > 0 -> R.string.classify_now_waiting
            else -> R.string.classify_now
        }, *(if (!running && pending > 0) arrayOf(pending) else emptyArray())))
    }
    Text(stringResource(if (pending == 0 && !running) R.string.classify_now_none else R.string.classify_now_help))
}

@Composable
private fun ColumnScope.LearningTab(app: SoricheApp, config: Configuration, failures: () -> Unit, runs: () -> Unit, mutate: Mutate) {
    val context = LocalContext.current
    val running = rememberWorkRunning(ManualWork.LEARN)
    Toggle(stringResource(R.string.learning), config.learning) { v -> mutate { app.edit { it.copy(learning = v) } } }
    Toggle(stringResource(R.string.auto_default), config.autoApplyDefaults) { v ->
        mutate { app.edit { it.copy(autoApplyDefaults = v) } }
    }
    Text(stringResource(R.string.auto_default_help))
    HorizontalDivider()
    Button(onClick = { ManualWork.learn(context) }, enabled = !running) {
        Text(stringResource(if (running) R.string.learn_now_running else R.string.learn_now))
    }
    Text(stringResource(R.string.learn_now_help))
    OutlinedButton(onClick = runs) { Text(stringResource(R.string.learning_log_open)) }
    OutlinedButton(onClick = failures) { Text(stringResource(R.string.failures_open)) }
}

@Composable
private fun ColumnScope.ArchiveTab(
    app: SoricheApp, config: Configuration, locked: Boolean, canRead: Boolean, lock: (Boolean) -> Unit, mutate: Mutate,
) {
    var clear by remember { mutableStateOf(false) }
    Toggle(stringResource(R.string.lock), locked, lock)
    if (locked) Text(stringResource(R.string.lock_capture_help))
    Choice(stringResource(R.string.retention), stringResource(R.string.days, config.retentionDays),
        listOf(1, 7, 30).map { it to stringResource(R.string.days, it) }) { days ->
        mutate { app.edit { it.copy(retentionDays = days) } }
    }
    Heading(R.string.language)
    LanguagePicker()
    OutlinedButton(onClick = { clear = true }, enabled = canRead) { Text(stringResource(R.string.clear)) }
    val context = LocalContext.current
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    Text(stringResource(R.string.settings_version, version), style = MaterialTheme.typography.bodySmall)
    if (clear) Confirm(R.string.clear_confirm, { clear = false }) { mutate { app.clear() } }
}

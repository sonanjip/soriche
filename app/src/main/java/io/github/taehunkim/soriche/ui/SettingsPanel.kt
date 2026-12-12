package io.github.taehunkim.soriche.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.*
import io.github.taehunkim.soriche.settings.Configuration

@Composable
internal fun SettingsPanel(
    app: SoricheApp, config: Configuration, connected: Boolean, locked: Boolean,
    canRead: Boolean, access: () -> Unit, notifications: () -> Unit, host: () -> Unit,
    setup: () -> Unit, manageApps: () -> Unit, exceptions: () -> Unit, lock: (Boolean) -> Unit, mutate: Mutate,
) {
    var clear by remember { mutableStateOf(false) }

    Form {
        OutlinedButton(onClick = manageApps) { Text(stringResource(R.string.managed)) }
        OutlinedButton(onClick = exceptions) { Text(stringResource(R.string.exceptions)) }
        HorizontalDivider()
        Text(stringResource(if (connected) R.string.access_yes else R.string.access_no))
        Button(onClick = access) { Text(stringResource(R.string.access)) }
        OutlinedButton(onClick = notifications) { Text(stringResource(R.string.permission)) }
        HostSetup(app, host, mutate)
        BatterySetup()
        Heading(R.string.language)
        LanguagePicker()
        TextButton(onClick = setup) { Text(stringResource(R.string.setup_title)) }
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
        Toggle(stringResource(R.string.auto_default), config.autoApplyDefaults) { v ->
            mutate { app.edit { it.copy(autoApplyDefaults = v) } }
        }
        Text(stringResource(R.string.auto_default_help))
        Toggle(stringResource(R.string.learning), config.learning) { v -> mutate { app.edit { it.copy(learning = v) } } }
        Toggle(stringResource(R.string.lock), locked, lock)
        if (locked) Text(stringResource(R.string.lock_capture_help))
        Choice(stringResource(R.string.retention), stringResource(R.string.days, config.retentionDays),
            listOf(1, 7, 30).map { it to stringResource(R.string.days, it) }) { days ->
            mutate { app.edit { it.copy(retentionDays = days) } }
        }
        OutlinedButton(onClick = { clear = true }, enabled = canRead) { Text(stringResource(R.string.clear)) }

    }
    if (clear) Confirm(R.string.clear_confirm, { clear = false }) { mutate { app.clear() } }
}

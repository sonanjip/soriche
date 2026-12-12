package io.github.taehunkim.soriche.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.rules.Action
import io.github.taehunkim.soriche.rules.AppIdentity
import androidx.compose.ui.platform.LocalContext

internal val Action.label get() = when (this) {
    Action.KEEP -> R.string.keep
    Action.REMOVE -> R.string.remove
    Action.REMIND -> R.string.remind
}

@Composable internal fun Form(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable internal fun Heading(id: Int) {
    Text(stringResource(id), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp))
}

@Composable internal fun Toggle(text: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked, change)
    }
}

@Composable internal fun Field(label: Int, text: String, change: (String) -> Unit) {
    OutlinedTextField(text, change, label = { Text(stringResource(label)) }, modifier = Modifier.fillMaxWidth())
}

@Composable internal fun <T> Choice(label: String, current: String, options: List<Pair<T, String>>, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("$label · $current") }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { (key, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { expanded = false; select(key) })
            }
        }
    }
}

@Composable internal fun ActionChoice(action: Action, select: (Action) -> Unit) {
    Choice(stringResource(R.string.outcome), stringResource(action.label),
        Action.entries.map { it to stringResource(it.label) }, select)
}

@Composable internal fun Confirm(text: Int, close: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = close, text = { Text(stringResource(text)) },
        confirmButton = { TextButton(onClick = { confirm(); close() }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}

@Composable internal fun Editor(title: Int, close: () -> Unit, enabled: Boolean = true, save: () -> Unit,
                               content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(title)) },
        text = { Form(content) },
        confirmButton = { TextButton(onClick = { save(); close() }, enabled = enabled) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}

/** "App name · profile N" for a rule's app; the package name when the app is gone. */
@Composable internal fun appName(app: AppIdentity, showProfile: Boolean = true): String {
    val pm = LocalContext.current.packageManager
    val label = remember(app) {
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(app.pkg, 0)).toString() }.getOrDefault(app.pkg)
    }
    return if (showProfile) stringResource(R.string.cohort, label, app.profile) else label
}

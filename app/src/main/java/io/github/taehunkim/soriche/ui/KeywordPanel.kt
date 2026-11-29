package io.github.taehunkim.soriche.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.*
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import java.util.UUID

@Composable
internal fun KeywordPanel(app: SoricheApp, config: Configuration, records: List<Snapshot>, mutate: Mutate) {
    val installed = rememberInstalledApps(app)
    val known = remember(installed, config.managed) { installed?.withKnown(config.managed) }
    val managed = known?.filter { it.identity in config.managed }
    val labels = remember(known) { known.orEmpty().associate { it.identity to it.label } }
    var editing by remember { mutableStateOf<Keyword?>(null) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Text(stringResource(R.string.exception_help))
            Button(onClick = { editing = Keyword(UUID.randomUUID().toString(), "") }) {
                Text(stringResource(R.string.new_keyword))
            }
        }
        if (config.keywords.isEmpty()) item { Text(stringResource(R.string.no_exception_keywords)) }
        items(config.keywords, key = Keyword::id) { kw ->
            HorizontalDivider()
            Text(kw.text, style = MaterialTheme.typography.titleMedium)
            Text(kw.apps?.joinToString { labels[it] ?: it.pkg } ?: stringResource(R.string.scope_all))
            Toggle(stringResource(R.string.enabled), kw.enabled) { value ->
                mutate { app.edit { latest ->
                    latest.copy(keywords = latest.keywords.map { if (it.id == kw.id) it.copy(enabled = value) else it })
                } }
            }
            Row {
                TextButton(onClick = { editing = kw }) { Text(stringResource(R.string.edit)) }
                TextButton(onClick = {
                    mutate { app.edit { it.copy(keywords = it.keywords.filterNot { item -> item.id == kw.id }) } }
                }) { Text(stringResource(R.string.delete)) }
            }
        }
    }
    editing?.let { original ->
        val adding = original.text.isEmpty()
        KeywordEditor(original.takeUnless { adding }, managed, records, { editing = null }) { edited ->
            mutate { app.edit { latest ->
                latest.copy(keywords = if (adding) latest.keywords + edited else
                    latest.keywords.map { if (it.id == edited.id) edited else it })
            } }
        }
    }
}

@Composable
private fun KeywordEditor(original: Keyword?, apps: List<ListedApp>?, records: List<Snapshot>,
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
        if (!all) AppSelector(apps?.withKnown(scope), scope, Modifier.height(250.dp)) { ids, enabled ->
            scope = if (enabled) scope + ids else scope - ids
        }
        Text(stringResource(R.string.preview, matches.size))
        matches.take(5).forEach { Text("${it.appLabel} · ${it.title}") }
    }
}

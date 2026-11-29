package io.github.taehunkim.soriche.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.taehunkim.soriche.ListedApp
import io.github.taehunkim.soriche.Mutate
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.SoricheApp
import io.github.taehunkim.soriche.launchableApps
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.rules.normalized
import io.github.taehunkim.soriche.settings.Configuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ManagedAppsPanel(app: SoricheApp, config: Configuration, mutate: Mutate) {
    val installed = rememberInstalledApps(app)
    val options = remember(installed, config.managed) { installed?.withKnown(config.managed) }
    Text(stringResource(R.string.managed_help))
    Text(stringResource(R.string.managed_count, config.managed.size), style = MaterialTheme.typography.labelLarge)
    AppSelector(options, config.managed, Modifier.fillMaxSize()) { ids, checked ->
        mutate {
            app.edit {
                it.copy(managed = if (checked) it.managed + ids else it.managed - ids)
            }
        }
    }
}

@Composable
internal fun rememberInstalledApps(app: SoricheApp): List<ListedApp>? {
    val installed by produceState<List<ListedApp>?>(null, app) {
        value = withContext(Dispatchers.IO) { app.launchableApps() }
    }
    return installed
}

internal fun List<ListedApp>.withKnown(selected: Set<AppIdentity>): List<ListedApp> =
    (this + selected.map { ListedApp(it, it.pkg) }).distinctBy(ListedApp::identity)

@Composable
internal fun AppSelector(
    apps: List<ListedApp>?, selected: Set<AppIdentity>, modifier: Modifier,
    change: (Set<AppIdentity>, Boolean) -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf("") }
    val term = normalized(filter)
    val visible = remember(apps, term) {
        apps.orEmpty().filter { term in normalized(it.label + " " + it.identity.pkg) }
    }
    val visibleIds = remember(visible) { visible.map(ListedApp::identity).toSet() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Field(R.string.search_apps, filter) { filter = it }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { change(visibleIds, true) }, enabled = visibleIds.any { it !in selected },
                modifier = Modifier.weight(1f)) {
                Text(stringResource(if (term.isEmpty()) R.string.select_all else R.string.select_matches))
            }
            TextButton(onClick = { change(visibleIds, false) }, enabled = visibleIds.any { it in selected },
                modifier = Modifier.weight(1f)) {
                Text(stringResource(if (term.isEmpty()) R.string.clear_all_selection else R.string.clear_matches))
            }
        }
        when {
            apps == null -> CircularProgressIndicator(Modifier.size(28.dp))
            apps.isEmpty() -> Text(stringResource(R.string.no_apps))
            visible.isEmpty() -> Text(stringResource(R.string.no_matching_apps))
            else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                items(visible, key = { it.identity.key }) { item ->
                    Toggle(stringResource(R.string.cohort, item.label, item.identity.profile), item.identity in selected) {
                        change(setOf(item.identity), it)
                    }
                }
            }
        }
    }
}

package io.github.taehunkim.soriche.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.SoricheApp
import io.github.taehunkim.soriche.archive.Failure
import io.github.taehunkim.soriche.archive.FailureKind

internal val Failure.reason: Int get() = FailureKind.entries.firstOrNull { it.name == kind }?.label ?: R.string.failure_other

@Composable
internal fun FailuresPanel(app: SoricheApp) {
    val failures by app.dao.observeFailures().collectAsStateWithLifecycle(emptyList())
    if (failures.isEmpty()) {
        Text(stringResource(R.string.failures_empty))
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        items(failures, key = Failure::id) { failure -> FailureRow(failure) }
    }
}

@Composable
private fun FailureRow(failure: Failure) {
    val task = when (failure.task) {
        Failure.LEARNING -> R.string.failure_task_learning
        Failure.DEFERRED -> R.string.failure_task_deferred
        else -> R.string.failure_task_classify
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(task) + " · " + DateUtils.getRelativeTimeSpanString(failure.at).toString() +
                if (failure.count > 1) " · " + stringResource(R.string.failures_times, failure.count) else "",
                style = MaterialTheme.typography.titleSmall)
            Text(stringResource(failure.reason))
            Text(listOfNotNull(failure.stage, failure.model, failure.message.takeIf { it.isNotBlank() }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

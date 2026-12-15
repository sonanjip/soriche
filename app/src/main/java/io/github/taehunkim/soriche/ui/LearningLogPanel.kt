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
import io.github.taehunkim.soriche.archive.LearningLog
import io.github.taehunkim.soriche.learning.LearningSummary
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.settings.Configuration

private fun statusLabel(status: String): Int = when (status) {
    "APPLIED" -> R.string.log_status_applied
    "SUGGESTED" -> R.string.log_status_suggested
    "REJECTED" -> R.string.log_status_rejected
    "SKIPPED_DISABLED" -> R.string.log_status_skipped_disabled
    "SKIPPED_EARLY" -> R.string.log_status_skipped_early
    "SKIPPED_NOT_ENOUGH" -> R.string.log_status_skipped_not_enough
    else -> R.string.log_status_unchanged
}

/** Every finished learning pass, also the ones that changed nothing. */
@Composable
internal fun LearningLogPanel(app: SoricheApp, config: Configuration) {
    val log by app.dao.observeLearningLog().collectAsStateWithLifecycle(emptyList())
    if (log.isEmpty()) {
        Text(stringResource(R.string.learning_log_empty))
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        items(log, key = LearningLog::id) { entry -> LogRow(entry, config) }
    }
}

@Composable
private fun LogRow(entry: LearningLog, config: Configuration) {
    val summary = remember(entry.summary) { LearningSummary.parse(entry.summary) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(statusLabel(entry.status)), style = MaterialTheme.typography.titleSmall)
            Text(DateUtils.getRelativeTimeSpanString(entry.at).toString() + " · " +
                stringResource(if (entry.manual) R.string.learning_log_manual else R.string.learning_log_auto),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (summary != null) {
                val identity = runCatching { AppIdentity.parse(summary.identity) }.getOrNull()
                val app = identity?.let { appName(it, config.managed.count { c -> c.pkg == it.pkg } > 1) } ?: summary.identity
                val category = config.categories.find { it.id == summary.category }?.name ?: summary.category
                val conditions = listOfNotNull(summary.channelName ?: summary.channel, summary.contains, summary.aiCondition)
                Text((listOf(app, category) + conditions).joinToString(" · "))
                Text(stringResource(R.string.diff_action_single, stringResource(summary.action.label)))
            }
        }
    }
}

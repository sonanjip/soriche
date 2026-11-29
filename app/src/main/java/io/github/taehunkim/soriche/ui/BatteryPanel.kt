package io.github.taehunkim.soriche.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.taehunkim.ondolsaem.sdk.OndolSaem
import io.github.taehunkim.soriche.R

/** Battery-optimization state of Soriche and OndolSaem; null when OndolSaem is not installed. */
private data class BatteryState(val soriche: Boolean, val host: Boolean?)

private fun Context.batteryState(): BatteryState {
    val power = getSystemService(PowerManager::class.java)
    val hostInstalled = runCatching { packageManager.getPackageInfo(OndolSaem.PACKAGE, 0) }.isSuccess
    return BatteryState(
        soriche = power.isIgnoringBatteryOptimizations(packageName),
        host = if (hostInstalled) power.isIgnoringBatteryOptimizations(OndolSaem.PACKAGE) else null,
    )
}

/**
 * Recommended, not required: the listener keeps receiving notifications, but archiving, classification through
 * OndolSaem, and cleanup run after the callback and must finish within the cleanup window.
 */
@Composable
internal fun BatterySetup() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(context.batteryState()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { state = context.batteryState() }
    Heading(R.string.battery)
    Text(stringResource(R.string.battery_help))
    Text(stringResource(if (state.soriche) R.string.battery_soriche_yes else R.string.battery_soriche_no))
    if (!state.soriche) OutlinedButton(onClick = {
        @SuppressLint("BatteryLife")
        val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri())
        runCatching { context.startActivity(request) }
            .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
    }) { Text(stringResource(R.string.battery_allow)) }
    when (state.host) {
        null -> Unit
        true -> Text(stringResource(R.string.battery_host_yes))
        false -> {
            Text(stringResource(R.string.battery_host_no))
            OutlinedButton(onClick = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${OndolSaem.PACKAGE}".toUri()))
                }
            }) { Text(stringResource(R.string.battery_host_open)) }
        }
    }
    if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
        Text(stringResource(R.string.battery_samsung), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

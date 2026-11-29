package io.github.taehunkim.soriche

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taehunkim.ondolsaem.sdk.OndolSaem
import io.github.taehunkim.soriche.capture.identity
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val archiveLock = booleanPreferencesKey("archive_lock")

class MainActivity : ComponentActivity() {
    private val app get() = application as SoricheApp
    private var unlocked by mutableStateOf(false)
    private val keyguard get() = getSystemService(KeyguardManager::class.java)
    private val auth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        unlocked = it.resultCode == RESULT_OK
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContent { MaterialTheme { Root() } }
    }

    override fun onStop() {
        unlocked = false
        super.onStop()
    }

    @Suppress("DEPRECATION")
    private fun unlock() {
        if (keyguard.isDeviceSecure) {
            keyguard.createConfirmDeviceCredentialIntent(getString(R.string.archive), getString(R.string.unlock))?.let(auth::launch)
        } else app.notice.value = getString(R.string.lock_setup)
    }

    @Composable
    private fun Root() {
        val config by remember {
            app.dao.observeSettings().map { it?.let { row -> Configuration.read(row.document) } ?: app.initial }
        }.collectAsStateWithLifecycle(app.initial)
        val locked by remember { app.preferences.data.map { it[archiveLock] ?: false } }
            .collectAsStateWithLifecycle(true)
        val connected by app.connected.collectAsStateWithLifecycle()
        val notice by app.notice.collectAsStateWithLifecycle()
        val allVersions by app.dao.history().collectAsStateWithLifecycle(emptyList())
        val canRead = !locked || unlocked
        val records = if (canRead) app.dao.observe().collectAsStateWithLifecycle(emptyList()).value else emptyList()
        var tab by remember { mutableIntStateOf(0) }
        var selected by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val snack = remember { SnackbarHostState() }
        val tabs = listOf(R.string.archive, R.string.rules, R.string.history, R.string.settings)
        fun mutate(block: suspend () -> Unit) {
            scope.launch {
                try { block() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { app.notice.value = getString(R.string.save_failed) }
            }
        }

        LaunchedEffect(notice) {
            notice?.let {
                snack.showSnackbar(it)
                app.notice.compareAndSet(it, null)
            }
        }
        BackHandler(selected != null || tab != 0) {
            if (selected != null) selected = null else tab = 0
        }
        Scaffold(snackbarHost = { SnackbarHost(snack) }, bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, label ->
                    val text = stringResource(label)
                    NavigationBarItem(selected = tab == i, onClick = { tab = i; selected = null },
                        icon = {
                            if (i == 2 && allVersions.any { it.unread }) Badge { Text(stringResource(R.string.new_update)) }
                            else Text(listOf("▤", "☷", "◷", "⚙")[i])
                        }, label = { Text(text) })
                }
            }
        }) { padding ->
            Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
                Text(stringResource(tabs[tab]), style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(vertical = 14.dp))
                when (tab) {
                    0 -> {
                        val record = records.find { it.life == selected }
                        when {
                            !canRead -> Button(onClick = ::unlock) { Text(stringResource(R.string.unlock)) }
                            record != null -> ArchiveDetail(app, config, record, { selected = null }, ::mutate)
                            else -> ArchiveList(app, config, records) { selected = it }
                        }
                    }
                    1 -> RulesPanel(app, config, ::mutate)
                    2 -> HistoryPanel(app, allVersions, ::mutate)
                    else -> SettingsPanel(app, config, records, connected, locked, canRead,
                        access = { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                        notifications = {
                            if (Build.VERSION.SDK_INT >= 33 &&
                                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                                !getPreferences(MODE_PRIVATE).getBoolean("asked_notifications", false)) {
                                getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply()
                                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                        },
                        host = { open(OndolSaem.approvalIntent()) },
                        lock = { enabled ->
                            when {
                                enabled && keyguard.isDeviceSecure -> mutate { app.preferences.edit { it[archiveLock] = true } }
                                enabled -> app.notice.value = getString(R.string.lock_setup)
                                canRead -> mutate { app.preferences.edit { it[archiveLock] = false } }
                                else -> unlock()
                            }
                        }, mutate = ::mutate)
                }
            }
        }
    }

    private fun open(intent: Intent) {
        if (runCatching { startActivity(intent) }.isFailure) app.notice.value = getString(R.string.unavailable)
    }
}

internal data class ListedApp(val identity: AppIdentity, val label: String)

internal fun Context.launchableApps(): List<ListedApp> {
    val launcher = getSystemService(LauncherApps::class.java)
    return runCatching {
        launcher.profiles.flatMap { profile ->
            launcher.getActivityList(null, profile).mapNotNull { activity ->
                val pkg = activity.applicationInfo.packageName
                if (pkg == packageName) null else identity(profile, pkg)?.let { ListedApp(it, activity.label.toString()) }
            }
        }.distinctBy { it.identity }.sortedBy { it.label.lowercase() }
    }.getOrDefault(emptyList())
}

internal fun Context.openSource(identity: AppIdentity): Boolean = runCatching {
    val launcher = getSystemService(LauncherApps::class.java)
    val profile = launcher.profiles.first { identity(it, identity.pkg) == identity }
    val component = launcher.getActivityList(identity.pkg, profile).first().componentName
    launcher.startMainActivity(component, profile, null, null)
}.isSuccess

internal typealias Mutate = ((suspend () -> Unit) -> Unit)

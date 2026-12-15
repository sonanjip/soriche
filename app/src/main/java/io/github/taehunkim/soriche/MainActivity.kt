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
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import android.view.WindowManager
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
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taehunkim.ondolsaem.sdk.OndolSaem
import io.github.taehunkim.soriche.capture.identity
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import java.io.IOException
import kotlinx.coroutines.launch

internal val archiveLock = booleanPreferencesKey("archive_lock")

private enum class SettingsPage { MAIN, APPS, KEYWORDS, FAILURES, RUNS }

private val setupComplete = booleanPreferencesKey("setup_complete")

class MainActivity : AppCompatActivity() {
    private val app get() = application as SoricheApp
    private var unlocked by mutableStateOf(false)
    private val keyguard get() = getSystemService(KeyguardManager::class.java)
    private val auth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        unlocked = it.resultCode == RESULT_OK
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    /** Bumped when a removal summary is opened: shows the archive filtered to removed notifications. */
    private var openRemoved by mutableIntStateOf(0)
    /** Bumped when a rule update notification is opened: shows the history tab. */
    private var openHistory by mutableIntStateOf(0)

    private fun handle(intent: Intent?) {
        if (intent?.getBooleanExtra(OPEN_REMOVED, false) == true) {
            intent.removeExtra(OPEN_REMOVED)
            openRemoved++
        }
        if (intent?.getBooleanExtra(OPEN_HISTORY, false) == true) {
            intent.removeExtra(OPEN_HISTORY)
            openHistory++
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Root()
            }
        }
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
        val storedConfig by remember {
            app.dao.observeSettings().map { it?.let { row -> Configuration.read(row.document) } ?: app.initial }
        }.collectAsStateWithLifecycle(app.initial)
        val config = remember(storedConfig) {
            storedConfig.copy(categories = storedConfig.categories.map { it.localizedDefaults(this) })
        }
        val preferences by remember {
            app.preferences.data.map<Preferences, Preferences?> { it }.catch { error ->
                if (error !is IOException) throw error
                app.notice.value = getString(R.string.save_failed)
                emit(preferencesOf(archiveLock to true))
            }
        }.collectAsStateWithLifecycle(null)
        val locked = preferences?.let { it[archiveLock] ?: false } ?: true
        SideEffect {
            if (locked) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val connected by app.connected.collectAsStateWithLifecycle()
        val notice by app.notice.collectAsStateWithLifecycle()
        val allVersions by app.dao.history().collectAsStateWithLifecycle(emptyList())
        val canRead = !locked || unlocked
        val records = if (canRead) app.dao.observe().collectAsStateWithLifecycle(emptyList()).value else emptyList()
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.MAIN) }
        var settingsTab by rememberSaveable { mutableIntStateOf(0) }
        var reopenSetup by rememberSaveable { mutableStateOf(false) }
        var selected by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val snack = remember { SnackbarHostState() }
        val tabs = listOf(
            R.string.archive to R.drawable.ic_tab_archive, R.string.rules to R.drawable.ic_tab_rules,
            R.string.history to R.drawable.ic_tab_history, R.string.settings to R.drawable.ic_tab_settings,
        )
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
        if (preferences == null) {
            Surface(Modifier.fillMaxSize()) {}
            return
        }
        if (preferences?.get(setupComplete) != true || reopenSetup) {
            fun finish() {
                mutate {
                    app.preferences.edit { it[setupComplete] = true }
                    reopenSetup = false
                    tab = 3
                }
            }
            BackHandler { finish() }
            Scaffold(snackbarHost = { SnackbarHost(snack) }) { padding ->
                Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
                    SetupPanel(app, connected, ::openNotificationAccess, ::allowNotifications,
                        { open(OndolSaem.approvalIntent()) }, ::mutate, ::finish)
                }
            }
            return
        }
        LaunchedEffect(openRemoved) {
            if (openRemoved > 0) {
                tab = 0
                selected = null
                settingsPage = SettingsPage.MAIN
            }
        }
        LaunchedEffect(openHistory) {
            if (openHistory > 0) {
                tab = 2
                selected = null
                settingsPage = SettingsPage.MAIN
            }
        }
        val onSettingsPage = tab == 3 && settingsPage != SettingsPage.MAIN
        val returnToSettings = { settingsPage = SettingsPage.MAIN }
        BackHandler(selected != null || tab != 0) {
            when {
                onSettingsPage -> returnToSettings()
                selected != null -> selected = null
                else -> tab = 0
            }
        }
        Scaffold(snackbarHost = { SnackbarHost(snack) }, bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, (label, icon) ->
                    val text = stringResource(label)
                    NavigationBarItem(selected = tab == i, onClick = {
                        tab = i
                        selected = null
                        returnToSettings()
                    },
                        icon = {
                            val hasUpdate = i == 2 && allVersions.any { it.unread }
                            BadgedBox(badge = { if (hasUpdate) Badge() }) {
                                Icon(painterResource(icon),
                                    contentDescription = if (hasUpdate) stringResource(R.string.new_update) else null,
                                    modifier = Modifier.size(26.dp))
                            }
                        }, label = { Text(text) })
                }
            }
        }) { padding ->
            Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
                val title = when {
                    !onSettingsPage -> tabs[tab].first
                    settingsPage == SettingsPage.APPS -> R.string.managed
                    settingsPage == SettingsPage.FAILURES -> R.string.failures_title
                    settingsPage == SettingsPage.RUNS -> R.string.learning_log_title
                    else -> R.string.exceptions
                }
                if (onSettingsPage) TextButton(onClick = returnToSettings) { Text(stringResource(R.string.settings_back)) }
                Text(stringResource(title), style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(vertical = 14.dp))
                when (tab) {
                    0 -> {
                        val record = records.find { it.life == selected }
                        when {
                            !canRead -> Button(onClick = ::unlock) { Text(stringResource(R.string.unlock)) }
                            record != null -> ArchiveDetail(app, config, record, { selected = null }, ::mutate)
                            else -> ArchiveList(app, config, records, openRemoved) { selected = it }
                        }
                    }
                    1 -> RulesPanel(app, config, records, allVersions, onOpenHistory = { tab = 2 }, mutate = ::mutate)
                    2 -> HistoryPanel(app, config, allVersions, ::mutate)
                    else -> when (settingsPage) {
                        SettingsPage.APPS -> ManagedAppsPanel(app, config, ::mutate)
                        SettingsPage.KEYWORDS -> KeywordPanel(app, config, records, ::mutate)
                        SettingsPage.FAILURES -> FailuresPanel(app)
                        SettingsPage.RUNS -> LearningLogPanel(app, config)
                        SettingsPage.MAIN -> SettingsPanel(app, config, connected, locked, canRead,
                            tab = settingsTab, onTab = { settingsTab = it },
                            access = ::openNotificationAccess,
                            notifications = ::allowNotifications,
                            setup = { reopenSetup = true },
                            manageApps = { settingsPage = SettingsPage.APPS },
                            exceptions = { settingsPage = SettingsPage.KEYWORDS },
                            failures = { settingsPage = SettingsPage.FAILURES },
                            runs = { settingsPage = SettingsPage.RUNS },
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
    }

    private fun openNotificationAccess() = open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))

    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("asked_notifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply()
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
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

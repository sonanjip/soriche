package io.github.taehunkim.soriche

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.rules.AppIdentity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test

class ArchiveScreenTest {
    @Test fun observationModeShowsRecordedOutcomeAndCorrection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as SoricheApp
        val ui = instrumentation.uiAutomation
        val setup = booleanPreferencesKey("setup_complete")
        val previous = runBlocking { app.preferences.data.first() }
        val identity = AppIdentity(0, "io.github.taehunkim.soriche.fixture")
        val capture = InstrumentationRegistry.getArguments().getString("capture") == "true"
        fun hold() { if (capture) SystemClock.sleep(3_000) }
        fun findText(label: String, startsWith: Boolean = false): AccessibilityNodeInfo {
            val deadline = SystemClock.uptimeMillis() + 10_000
            do {
                val roots = listOfNotNull(ui.rootInActiveWindow) + ui.windows.mapNotNull { it.root }
                roots.firstNotNullOfOrNull { root ->
                    fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                        val matches = listOfNotNull(node.text, node.contentDescription).any {
                            val text = it.toString().trim()
                            if (startsWith) text.startsWith(label) else text == label
                        }
                        if (matches && node.isVisibleToUser) return node
                        for (index in 0 until node.childCount) {
                            val child = node.getChild(index) ?: continue
                            find(child)?.let { return it }
                        }
                        return null
                    }
                    find(root)
                }?.let { return it }
                SystemClock.sleep(100)
            } while (SystemClock.uptimeMillis() < deadline)
            error("Visible text missing: $label")
        }

        val now = System.currentTimeMillis()
        val row = Snapshot(
            life = "review-leaflet", revision = 1, key = "review:leaflet", identity = identity.key,
            appLabel = "Sample Shop", channel = "offers", groupKey = null, postedAt = now, capturedAt = now,
            title = "Weekend offer", body = "Save 15% on field notebooks this weekend.", conversation = "[]",
            buttons = "[]", format = "text", progress = null, progressMax = 0, indeterminate = false,
            icon = null, image = null, assetsIncomplete = false, protected = false, exceptionId = null,
            settingsVersion = 0, exceptionVersion = 0, category = "ads", result = "OBSERVED_REMOVE", observedFromPost = true,
        )
        val previousConfig = runBlocking { app.configuration() }
        val correctedCategory = previousConfig.categories.first { it.id != "ads" }.localizedDefaults(app).name
        try {
            runBlocking {
                app.preferences.edit { it[setup] = true; it[archiveLock] = false }
                app.edit { it.copy(automatic = false) }
                app.dao.put(row)
                app.dao.put(row.copy(life = "review-delivery", key = "review:delivery", title = "Order dispatched",
                    body = "Your field notebook is on its way.", result = "OBSERVED_KEEP", category = null,
                    postedAt = now - 60_000, capturedAt = now - 60_000))
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                findText(app.getString(R.string.archive_observation_mode))
                val title = findText(row.title)
                val click = generateSequence(title) { it.parent }.first { it.isClickable }
                hold()
                check(click.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val correction = findText(app.getString(R.string.classification_change), startsWith = true)
                hold()
                check(generateSequence(correction) { it.parent }.first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val option = findText(correctedCategory)
                check(generateSequence(option) { it.parent }.first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                findText(app.getString(R.string.classification_manual))
                hold()
            }
        } finally {
            runBlocking {
                app.dao.delete(row.life)
                app.dao.delete("review-delivery")
                app.edit { it.copy(automatic = previousConfig.automatic) }
                app.preferences.edit { preferences ->
                    listOf(setup, archiveLock).forEach { key ->
                        val value = previous[key]
                        if (value == null) preferences.remove(key) else preferences[key] = value
                    }
                }
            }
        }
    }
}

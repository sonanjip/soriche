package io.github.taehunkim.soriche

import android.view.accessibility.AccessibilityNodeInfo
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.taehunkim.soriche.archive.Failure
import io.github.taehunkim.soriche.archive.FailureKind
import io.github.taehunkim.soriche.archive.LearningLog
import io.github.taehunkim.soriche.archive.LearningRun
import io.github.taehunkim.soriche.ui.reason
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningStatusTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as SoricheApp

    @Test fun onlyACompletedPassClearsTheCurrentLearningWarning() = runBlocking {
        val setupComplete = booleanPreferencesKey("setup_complete")
        val previous = app.preferences.data.first()
        app.clear()
        try {
            app.preferences.edit {
                it[setupComplete] = true
                it[archiveLock] = false
            }
            val failureTime = System.currentTimeMillis() - 1_000
            val failure = Failure(at = failureTime, task = Failure.LEARNING, stage = "PROPOSE",
                kind = FailureKind.FOREGROUND_REQUIRED.name, code = null, model = null, message = "")
            app.dao.failure(failure)
            val warning = app.getString(R.string.failure_last_learning, app.getString(failure.reason))
            ActivityScenario.launch(MainActivity::class.java).use {
                val rules = checkNotNull(awaitText(app.getString(R.string.rules)))
                val tab = generateSequence(rules) { it.parent }.first { it.isClickable }
                assertTrue(tab.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                assertNotNull("The latest failure should be visible", awaitText(warning))

                app.dao.learningLog(LearningLog(at = failureTime + 300, status = "SKIPPED_NOT_ENOUGH",
                    summary = "", model = "", manual = true))
                assertNotNull("A skipped pass must leave the warning visible", findText(warning))

                app.dao.learningLog(LearningLog(at = failureTime + 200, status = "SUGGESTED",
                    summary = "", model = "test@1", manual = true))
                app.dao.run(LearningRun(status = "SUGGESTED"))
                assertNotNull("The completed run should be shown", awaitText(app.getString(R.string.run_suggested)))
                repeat(40) {
                    if (findText(warning) == null) return@runBlocking
                    delay(100)
                }
                throw AssertionError("The Rules tab still shows a failure from before the completed pass")
            }
        } finally {
            app.clear()
            app.preferences.edit { preferences ->
                for (key in listOf(setupComplete, archiveLock)) {
                    val value = previous[key]
                    if (value == null) preferences.remove(key) else preferences[key] = value
                }
            }
        }
    }

    private suspend fun awaitText(label: String): AccessibilityNodeInfo? {
        repeat(50) {
            findText(label)?.let { return it }
            delay(100)
        }
        return null
    }

    private fun findText(label: String): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) return node
            return (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::find) }
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::find)
    }
}

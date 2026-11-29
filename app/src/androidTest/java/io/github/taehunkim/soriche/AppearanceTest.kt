package io.github.taehunkim.soriche

import android.content.res.Configuration
import android.view.WindowManager
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.taehunkim.soriche.rules.Category
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class AppearanceTest {
    private val app = ApplicationProvider.getApplicationContext<SoricheApp>()

    @Test fun archiveLockControlsCaptureWithoutRelaunch(): Unit = runBlocking {
        val previous = app.preferences.data.first()[archiveLock]
        try {
            app.preferences.edit { it.remove(archiveLock) }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.awaitCaptureBlocked(false)
                app.preferences.edit { it[archiveLock] = true }
                activity.awaitCaptureBlocked(true)
                app.preferences.edit { it[archiveLock] = false }
                activity.awaitCaptureBlocked(false)
            }
        } finally {
            app.preferences.edit {
                if (previous == null) it.remove(archiveLock) else it[archiveLock] = previous
            }
        }
    }

    @Test fun translatedDefaultsKeepCustomCategoryText() {
        val korean = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale.KOREAN) })
        val category = Category("ads", "Advertising", "Only recurring offers")
        val translated = category.localizedDefaults(korean)
        assertEquals("광고", translated.name)
        assertEquals(category.description, translated.description)
    }

    private suspend fun ActivityScenario<MainActivity>.awaitCaptureBlocked(expected: Boolean) = withTimeout(5_000) {
        var blocked = !expected
        while (blocked != expected) {
            onActivity { blocked = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
            if (blocked != expected) delay(50)
        }
    }
}

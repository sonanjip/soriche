package io.github.taehunkim.soriche

import kotlinx.coroutines.flow.first
import androidx.datastore.preferences.core.edit
import android.os.Build
import android.app.NotificationManager
import android.Manifest
import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.os.Process
import android.os.ParcelFileDescriptor
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.capture.*
import io.github.taehunkim.soriche.rules.*
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PipelineTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SoricheApp
    private val pkg = "io.github.taehunkim.soriche.fixture"
    private val identity = checkNotNull(app.identity(Process.myUserHandle(), pkg))
    private val calls = AtomicInteger()
    private val execution = AtomicInteger()
    private val started = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val finished = CompletableDeferred<Unit>()
    private var block = false
    private var modelFails = false
    private var defaultCategoryId = "ads"
    private var conditionScorer: (Snapshot, String) -> Float = { _, _ -> 0f }
    private val driver = object : CaptureDriver {
        override fun epoch() = 0L
        override fun current(event: CaptureEvent.Post) = true
        override fun execute(event: CaptureEvent.Post, snapshot: Snapshot, remove: Boolean, post: () -> Boolean): Boolean {
            execution.incrementAndGet()
            assertTrue(remove)
            assertTrue(app.submit(CaptureEvent.Remove(event.stamp, System.currentTimeMillis(), 10, true)))
            return true
        }
    }

    @Before fun prepare() = runBlocking {
        app.clear()
        defaultCategoryId = "ads"
        conditionScorer = { _, _ -> 0f }
        app.edit {
            app.initial.copy(managed = setOf(identity), automatic = true,
                categories = app.initial.categories.map { c -> if (c.id == "ads") c.copy(action = Action.REMOVE) else c })
        }
        app.modelOverride = object : Models {
            override suspend fun classify(snapshot: Snapshot, categories: List<Category>): Classification {
                calls.incrementAndGet()
                started.complete(Unit)
                if (block) release.await()
                finished.complete(Unit)
                if (modelFails) error("fake model unavailable")
                return Classification(categories.first { it.id == defaultCategoryId }, "fake@1")
            }
            override suspend fun evaluate(
                snapshot: Snapshot,
                categories: List<Category>,
                aiConditions: List<String>,
            ): EvaluationResult {
                val base = classify(snapshot, categories)
                val scores = aiConditions.associate { normalized(it) to conditionScorer(snapshot, it) }
                return EvaluationResult(base.category, base.model, scores)
            }
            override suspend fun decisionModel() = "fake@1"
            override suspend fun propose(data: String) = error("fixture is for capture")
        }
    }

    @After fun cleanup() = runBlocking {
        release.complete(Unit)
        app.modelOverride = null
        app.clear()
        app.edit { app.initial }
    }

    @Test fun deferredClassificationPreservesOriginalAndClassifiesArchive(): Unit = runBlocking {
        app.edit { it.copy(deferClassification = true) }
        val life = post()
        await(life, "AI_PENDING")
        assertEquals(0, calls.get())
        app.classifyDeferred { true }
        val result = await(life, "AI_CLASSIFIED")
        assertEquals("ads", result.category)
        assertEquals(1, calls.get())
        assertEquals(0, execution.get())
    }

    @Test fun deferredClassificationKeepsPendingWhenIdleEndsOrSettingsChange(): Unit = runBlocking {
        app.edit { it.copy(deferClassification = true) }
        val life = post()
        await(life, "AI_PENDING")
        block = true
        val job = async { app.classifyDeferred { true } }
        withTimeout(5_000) { started.await() }
        app.edit { it.copy(keywords = listOf(Keyword("protected", "alert", setOf(identity)))) }
        release.complete(Unit)
        job.await()
        assertEquals("AI_PENDING", app.dao.snapshot(life)?.result)
        app.classifyDeferred { true }
        assertEquals("EXCEPTION", app.dao.snapshot(life)?.result)
        assertEquals("keyword:protected", app.dao.snapshot(life)?.exceptionId)
        assertFalse(checkNotNull(app.dao.snapshot(life)).aiPending)
        assertEquals(0, execution.get())
    }

    @Test fun deferredClassificationDoesNotStartOutsideIdle(): Unit = runBlocking {
        app.edit { it.copy(deferClassification = true) }
        val life = post()
        await(life, "AI_PENDING")
        app.classifyDeferred { false }
        assertEquals("AI_PENDING", app.dao.snapshot(life)?.result)
        assertEquals(0, calls.get())
    }

    @Test fun deferredModeAppliesCategoryIndependentManualRule(): Unit = runBlocking {
        app.edit { it.copy(deferClassification = true, rules = listOf(
            Rule("manual", identity, null, Action.REMOVE, false, 0, contains = "alert"))) }
        val result = await(post(), "REMOVED")
        assertEquals("manual", result.rule)
        assertEquals(0, calls.get())
        assertEquals(1, execution.get())
        assertTrue(result.aiPending)
        app.classifyDeferred { true }
        val classified = checkNotNull(app.dao.snapshot(result.life))
        assertEquals("REMOVED", classified.result)
        assertEquals("ads", classified.category)
        assertFalse(classified.aiPending)
        assertEquals(1, execution.get())
    }

    @Test fun deferredModeWaitsWhenManualRuleDependsOnCategory(): Unit = runBlocking {
        app.edit { it.copy(deferClassification = true, rules = listOf(
            Rule("manual", identity, "ads", Action.REMOVE, false, 0))) }
        await(post(), "AI_PENDING")
        assertEquals(0, calls.get())
        assertEquals(0, execution.get())
    }

    @Test fun deferredClassificationRechecksUpdatedRevision(): Unit = runBlocking {
        app.edit { it.copy(deferClassification = true) }
        val life = post()
        await(life, "AI_PENDING")
        block = true
        val job = async { app.classifyDeferred { true } }
        withTimeout(5_000) { started.await() }
        post(notification = fixtureBuilder().setOngoing(true).build(), life = life, revision = 2)
        await(life, "SYSTEM_PROTECTED")
        release.complete(Unit)
        job.await()
        assertEquals("SYSTEM_PROTECTED", app.dao.snapshot(life)?.result)
        assertEquals(0, execution.get())
    }

    @Test fun exceptionIsArchivedWithoutUsingModel(): Unit = runBlocking {
        app.edit { it.copy(keywords = listOf(Keyword("fixture", "ＡＬＥＲＴ", setOf(identity)))) }
        val life = post()
        val entry = await(life, "EXCEPTION")
        assertEquals("keyword:fixture", entry.exceptionId)
        assertEquals(0, calls.get())
        assertEquals(0, execution.get())
    }

    @Test fun exceptionAddedWhileModelRunsPreventsRemoval(): Unit = runBlocking {
        block = true
        val life = post()
        withTimeout(5_000) { started.await() }
        app.edit { it.copy(keywords = listOf(Keyword("protected", "alert", setOf(identity)))) }
        release.complete(Unit)
        withTimeout(5_000) { finished.await() }
        val next = post()
        await(next, "EXCEPTION")
        await(life, "EXCEPTION")
        assertEquals(0, execution.get())
    }

    @Test fun confirmedRemovalAndFeedbackPauseCategory(): Unit = runBlocking {
        val life = post()
        assertEquals("category:ads", await(life, "REMOVED").rule)
        app.feedback(life)
        val next = post()
        await(next, "KEPT")
        assertTrue(checkNotNull(app.dao.snapshot(life)).feedback)
        assertEquals(1, execution.get())
    }

    @Test fun removalSummaryPostsAtTheCountAndCountsOnlyNewRemovals(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = app.getSystemService(NotificationManager::class.java)
        fun summaries() = manager.activeNotifications.count { it.tag == "removal-digest" }
        manager.cancel("removal-digest", 1)
        app.edit { it.copy(digest = true, digestCount = 3, digestHours = 24) }
        val since = System.currentTimeMillis() - 1
        app.preferences.edit { it[digestSince] = since }

        repeat(2) { await(post(), "REMOVED") }
        assertEquals(2, app.dao.removedSince(since).size)
        assertEquals(since, app.preferences.data.first()[digestSince])
        assertEquals(0, summaries())

        await(post(), "REMOVED")
        withTimeout(5_000) { while (summaries() == 0) delay(25) }
        val moved = withTimeout(5_000) {
            checkNotNull(app.preferences.data.first { (it[digestSince] ?: since) > since }[digestSince])
        }
        manager.cancel("removal-digest", 1)

        await(post(), "REMOVED")
        delay(300)
        assertEquals(1, app.dao.removedSince(moved).size)
        assertEquals(0, summaries())
    }

    @Test fun modelErrorRetainsOriginal(): Unit = runBlocking {
        modelFails = true
        await(post(), "MODEL_UNAVAILABLE")
        assertEquals(0, execution.get())
    }

    @Test fun reconnectBaselineDoesNotRemove(): Unit = runBlocking {
        await(post(observed = false), "KEPT")
        assertEquals(0, execution.get())
    }

    @Test fun expandedInboxLinesTakePrecedenceOverCollapsedSummary(): Unit = runBlocking {
        app.edit { it.copy(keywords = listOf(Keyword("inbox", "expanded secret"))) }
        val notification = fixtureBuilder().setContentText("Collapsed summary")
            .setStyle(Notification.InboxStyle().addLine("Expanded secret")).build()
        val entry = await(post(notification = notification), "EXCEPTION")
        assertTrue(entry.fields.any { "Expanded secret" in it })
        assertEquals(0, calls.get())
    }

    @Test fun queuedPostDoesNotAdoptNewAutomationSetting(): Unit = runBlocking {
        app.edit { it.copy(automatic = false) }
        val receivedVersion = app.policyVersion
        app.edit { it.copy(automatic = true) }
        val life = post(receivedVersion = receivedVersion)
        await(life, "KEPT")
        assertEquals(0, execution.get())
    }

    @Test fun rollbackPreservesExceptionsAndHoldsChangedLearnedScope(): Unit = runBlocking {
        val before = app.configuration().version
        val learned = Rule("fixture", identity, "ads", Action.REMOVE, true, 0, model = "fake@1")
        app.edit("fixture") { it.copy(rules = listOf(learned)) }
        app.edit { it.copy(keywords = listOf(Keyword("protected", "alert", setOf(identity)))) }
        app.rollback(before)
        val after = app.configuration()
        assertTrue(after.rules.isEmpty())
        assertTrue(learned.scopeKey in after.learningBlocked)
        assertEquals("keyword:protected", after.exception(identity, listOf("alert")))
    }

    @Test fun editingAnArchiveCategoryDoesNotRunCleanupAndIsReusedForExactRepeats(): Unit = runBlocking {
        app.edit { it.copy(automatic = false) }
        val life = post()
        val original = await(life, "OBSERVED_REMOVE")
        app.correctCategory(life, original.revision, "personal")
        val edited = checkNotNull(app.dao.snapshot(life))
        assertEquals("ads", edited.category)
        assertEquals("personal", edited.displayCategory)
        assertEquals(original.result, edited.result)
        assertEquals(0, execution.get())

        app.edit { config ->
            config.copy(automatic = true, categories = config.categories.map {
                if (it.id == "personal") it.copy(action = Action.REMOVE) else it
            })
        }
        val repeat = await(post(), "KEPT_FROM_CORRECTION")
        assertEquals("personal", repeat.displayCategory)
        assertNull(repeat.correctedCategory)
        assertEquals(1, calls.get())
        assertEquals(0, execution.get())

        app.correctCategory(life, original.revision, null)
        assertEquals("ads", app.dao.snapshot(life)?.displayCategory)
        assertNull(app.dao.snapshot(life)?.correctedAt)
        assertEquals("ads", await(post(), "REMOVED").displayCategory)
        assertEquals(2, calls.get())
    }

    @Test fun correctingAnArchiveEntryInvalidatesOutstandingInferenceForIt(): Unit = runBlocking {
        block = true
        val life = post()
        withTimeout(5_000) { started.await() }
        val row = checkNotNull(app.dao.snapshot(life))
        app.correctCategory(life, row.revision, "personal")
        release.complete(Unit)
        await(post(), "KEPT_FROM_CORRECTION")
        assertEquals("personal", app.dao.snapshot(life)?.displayCategory)
        assertEquals(0, execution.get())
    }

    @Test fun missingImagePreservesOriginal(): Unit = runBlocking {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 31)
        val picture = android.graphics.drawable.Icon.createWithContentUri("content://fixture.missing/image")
        val notification = fixtureBuilder().setStyle(Notification.BigPictureStyle().bigPicture(picture)).build()
        val entry = await(post(notification = notification), "ASSET_ERROR")
        assertTrue(entry.assetsIncomplete)
        assertEquals(0, calls.get())
        assertEquals(0, execution.get())
    }

    @Test fun updatedRevisionInvalidatesInflightDecision(): Unit = runBlocking {
        block = true
        val life = post()
        withTimeout(5_000) { started.await() }
        post(notification = fixtureBuilder().setOngoing(true).build(), life = life, revision = 2)
        await(life, "SYSTEM_PROTECTED")
        release.complete(Unit)
        withTimeout(5_000) { finished.await() }
        assertEquals(2L, app.dao.snapshot(life)?.revision)
        assertEquals(0, execution.get())
    }

    @Test fun deterministicClassificationRuleAssignsCategoryAndExecutesTargetRuleWithoutNli(): Unit = runBlocking {
        defaultCategoryId = "utility" // NLI would say utility (KEEP), but classification rule maps "[특가]" -> ads (REMOVE).
        val clsRule = ClassificationRule(
            id = "cls-promo",
            app = identity,
            category = "ads",
            learned = false,
            contains = "[특가]",
        )
        app.edit { it.copy(classificationRules = listOf(clsRule)) }

        val promoNotif = fixtureBuilder().setContentTitle("[특가] 오늘만 반값").build()
        val removed = await(post(notification = promoNotif), "REMOVED")
        assertEquals("ads", removed.category)
        assertEquals("cls-promo", removed.classificationRule)
        assertEquals(0, calls.get())
        assertEquals(1, execution.get())

        val normalNotif = fixtureBuilder().setContentTitle("배송 출발 안내").build()
        val kept = await(post(notification = normalNotif), "KEPT")
        assertEquals("utility", kept.category)
        assertNull(kept.classificationRule)
        assertEquals(1, calls.get())
        assertEquals(1, execution.get())
    }

    @Test fun aiConditionSubRuleScoresInSingleBatchAndRemovesOnlyMatchingTopic(): Unit = runBlocking {
        defaultCategoryId = "utility"
        val aiRule = Rule(
            id = "ai-point",
            app = identity,
            category = "utility",
            action = Action.REMOVE,
            learned = true,
            order = 0,
            model = "fake@1",
            aiCondition = "출석 포인트 적립",
        )
        conditionScorer = { snap, cond ->
            if ("출석" in cond && "출석" in snap.title) 0.85f else 0.15f
        }
        app.edit { it.copy(rules = listOf(aiRule)) }

        val pointNotif = fixtureBuilder().setContentTitle("오늘의 출석 포인트 10원 적립").build()
        val removed = await(post(notification = pointNotif), "REMOVED")
        assertEquals("ai-point", removed.rule)
        assertEquals(1, calls.get())
        assertEquals(1, execution.get())

        val deliveryNotif = fixtureBuilder().setContentTitle("주문하신 상품이 배송 출발했습니다").build()
        val kept = await(post(notification = deliveryNotif), "KEPT")
        assertEquals("category:utility", kept.rule)
        assertEquals(2, calls.get())
        assertEquals(1, execution.get())
    }

    @Test fun androidReportsListenerCancellation(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realListener") == "true")
        val shell = checkNotNull(app.identity(Process.myUserHandle(), "com.android.shell"))
        app.edit { it.copy(managed = setOf(shell)) }
        NotificationListenerService.requestRebind(ComponentName(app, SoricheListener::class.java))
        assertTrue("Listener did not reconnect after instrumentation started", withTimeoutOrNull(15_000) {
            while (!app.connected.value) delay(100)
            true
        } ?: false)
        val tag = "soriche-fixture-${UUID.randomUUID()}"
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val command = "cmd notification post -t SoricheFixture $tag ControlledExample"
        val response = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
        assertFalse(response, response.contains("Error", ignoreCase = true))
        val row = withTimeoutOrNull(15_000) {
            while (true) {
                val entry = app.dao.snapshots().firstOrNull { it.app == shell && tag in it.key }
                if (entry?.result == "REMOVED") return@withTimeoutOrNull entry
                delay(100)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
        val status = app.dao.snapshots().map { it.result }
        assertNotNull("Shell command: $response, observed results: $status, model calls: ${calls.get()}", row)
        assertEquals("fake@1", row!!.model)
        assertEquals(1, calls.get())
        assertEquals(0, execution.get())
    }

    @Suppress("DEPRECATION")
    private fun fixtureBuilder() = Notification.Builder(app, "fixture").setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("Test alert").setContentText("Fixture only").setVisibility(Notification.VISIBILITY_PUBLIC)

    @Suppress("DEPRECATION")
    private fun post(observed: Boolean = true, notification: Notification = fixtureBuilder().build(),
                     receivedVersion: Long = app.policyVersion, life: String = UUID.randomUUID().toString(),
                     revision: Long = 1): String {
        val id = life
        val now = System.currentTimeMillis()
        val sbn = StatusBarNotification(pkg, pkg, id.hashCode(), id, Process.myUid(), 0, 0, notification,
            Process.myUserHandle(), now)
        assertTrue(app.submit(CaptureEvent.Post(sbn, Stamp(id, revision, observed, 0), now, driver, app.captureEpoch, receivedVersion)))
        return id
    }

    private suspend fun await(life: String, result: String): Snapshot = withTimeout(10_000) {
        while (true) {
            val snapshot = app.dao.snapshot(life)
            if (snapshot?.result == result) return@withTimeout snapshot
            delay(25)
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }
}

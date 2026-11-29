package io.github.taehunkim.soriche

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import androidx.room.withTransaction
import androidx.work.*
import io.github.taehunkim.ondolsaem.sdk.IdleState
import io.github.taehunkim.ondolsaem.sdk.OndolSaemClient
import io.github.taehunkim.soriche.archive.*
import io.github.taehunkim.soriche.capture.*
import io.github.taehunkim.soriche.learning.*
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

internal const val DAY = 86_400_000L
internal val SoricheApp.preferences by preferencesDataStore(name = "interface")

class SoricheApp : Application() {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val gate = Mutex()
    internal val db by lazy { Room.databaseBuilder(this, ArchiveDatabase::class.java, "archive")
        .addMigrations(archiveMigration1To2, archiveMigration2To3).build() }
    internal val dao get() = db.dao()
    internal val assets by lazy { Assets(this) }
    internal val client by lazy { OndolSaemClient(this) }
    private val hostModels by lazy { OndolModels(client) }
    @Volatile internal var modelOverride: Models? = null
    internal val models: Models get() = modelOverride ?: hostModels
    internal suspend fun testDecision() = hostModels.testDecision()
    @Volatile internal var policyVersion = -1L
        private set
    @Volatile internal var captureEpoch = 0L
        private set
    @Volatile private var admittedPackages: Set<String>? = null
    internal fun mayCollect(pkg: String) = admittedPackages?.contains(pkg) != false

    private fun Configuration.admitted() = if (collecting) managed.map { it.pkg }.toSet() else emptySet()
    internal val idle by lazy { IdleState(this) }
    internal val notice = MutableStateFlow<String?>(null)
    internal val connected = MutableStateFlow(false)
    internal val actions = RuntimeActions()
    private val posts = Channel<CaptureEvent>(128)
    private val infer = Channel<Inference>(64)
    internal val initial by lazy {
        Configuration(categories = builtInCategories.map { (id, labels) ->
            Category(id, getString(labels.first), getString(labels.second))
        })
    }

    override fun onCreate() {
        super.onCreate()
        idle.watchScreen()
        scope.launch {
            attempt {
                gate.withLock {
                    if (dao.settings() == null) dao.settings(SettingsRow(document = initial.json()))
                    val config = configuration()
                    policyVersion = config.version
                    admittedPackages = config.admitted()
                    dao.failPendingRemovals()
                    prune()
                    assets.pruneOrphans(dao.snapshots())
                }
            }
            for (event in posts) attempt { process(event) }
        }
        scope.launch { for (job in infer) attempt { classify(job) } }
        val work = WorkManager.getInstance(this)
        work.enqueueUniquePeriodicWork("learn", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<LearningWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).build()).build())
        work.enqueueUniquePeriodicWork("retention", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RetentionWorker>(1, TimeUnit.HOURS).build())
    }

    private suspend fun attempt(block: suspend () -> Unit) {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { notice.value = getString(R.string.archive_error) }
    }

    internal fun submit(event: CaptureEvent): Boolean =
        posts.trySend(event).isSuccess.also { if (!it) notice.value = getString(R.string.queue_error) }

    internal suspend fun configuration() = dao.settings()?.let { Configuration.read(it.document) } ?: initial

    internal suspend fun edit(reason: String? = null, update: (Configuration) -> Configuration) = gate.withLock {
        change(configuration(), reason = reason, transform = update)
        prune()
    }

    // Caller holds gate. Settings, rules, and all decisions share one version fence.
    internal suspend fun change(
        old: Configuration, reason: String? = null, affected: Int = 0, unread: Boolean = false,
        transform: (Configuration) -> Configuration,
    ): Configuration {
        val edited = transform(old)
        if (edited == old) return old
        val exceptionsChanged = edited.keywords != old.keywords
        val next = edited.copy(version = old.version + 1,
            exceptionVersion = old.exceptionVersion + if (exceptionsChanged) 1 else 0)
        db.withTransaction {
            dao.settings(SettingsRow(document = next.json()))
            if (reason != null) {
                // History only stores rule and category settings. Exception settings and pauses live independently.
                if (dao.version(old.version) == null) {
                    dao.version(RuleVersion(old.version, System.currentTimeMillis(), old.historyJson(), "BASELINE", 0, false))
                }
                dao.version(RuleVersion(next.version, System.currentTimeMillis(), next.historyJson(), reason, affected, unread))
            }
        }
        if (old.managed != next.managed || old.collecting != next.collecting) captureEpoch++
        admittedPackages = next.admitted()
        policyVersion = next.version
        return next
    }

    private fun Configuration.historyJson() = Configuration(categories = categories, rules = rules).json()

    internal suspend fun rollback(version: Long) = gate.withLock {
        val prior = dao.version(version)?.let { Configuration.read(it.configuration) } ?: return@withLock
        change(configuration(), getString(R.string.rollback_reason)) { current ->
            val changedLearned = ((current.rules - prior.rules.toSet()) + (prior.rules - current.rules.toSet()))
                .filter(Rule::learned).map(Rule::scopeKey)
            current.copy(categories = prior.categories, rules = prior.rules,
                learningBlocked = current.learningBlocked + changedLearned)
        }
    }

    internal suspend fun prune() {
        val now = System.currentTimeMillis()
        val cutoff = now - configuration().retentionDays * DAY
        dao.expired(cutoff).forEach { deleteLocked(it) }
        dao.pruneEvents(now - 30 * DAY)
    }

    internal suspend fun delete(life: String) = gate.withLock { dao.snapshot(life)?.let { deleteLocked(it) } }
    private suspend fun deleteLocked(row: Snapshot) {
        dao.delete(row.life)
        actions.forget(row.life)
        assets.remove(row.icon)
        assets.remove(row.image)
        getSystemService(NotificationManager::class.java).cancel(row.life, 1)
    }

    internal suspend fun clear() = gate.withLock {
        db.withTransaction {
            dao.clear()
            dao.clearHistory()
            dao.run(LearningRun(cursor = dao.lastEvent()))
            change(configuration()) { it.copy(rules = it.rules.filterNot(Rule::learned)) }
        }
        captureEpoch++
        actions.clear()
        assets.pruneOrphans(emptyList())
        getSystemService(NotificationManager::class.java).cancelAll()
    }

    internal suspend fun correctCategory(life: String, revision: Long, category: String?) = gate.withLock {
        val row = dao.snapshot(life)?.takeIf { it.revision == revision } ?: return@withLock
        if (category != null && configuration().categories.none { it.id == category }) return@withLock
        if (row.correctedCategory == category || (row.correctedCategory == null && row.category == category)) return@withLock
        val now = System.currentTimeMillis()
        db.withTransaction {
            dao.put(row.copy(correctedCategory = category, correctedAt = now.takeIf { category != null }))
            dao.event(Observation(life = life, revision = revision, at = now,
                kind = if (category == null) "CLASSIFICATION_RESTORED" else "CLASSIFICATION_CORRECTED"))
        }
    }

    internal suspend fun feedback(life: String) = gate.withLock {
        val row = dao.snapshot(life) ?: return@withLock
        if (row.result != "REMOVED" || row.feedback) return@withLock
        db.withTransaction {
            dao.put(row.copy(feedback = true))
            dao.event(Observation(life = life, revision = row.revision, at = System.currentTimeMillis(), kind = "FALSE_POSITIVE"))
            change(configuration(), getString(R.string.feedback_reason)) {
                it.copy(paused = it.paused + listOfNotNull(row.rule))
            }
        }
    }

    internal suspend fun opened(life: String) = gate.withLock {
        dao.snapshot(life)?.let {
            dao.event(Observation(life = life, revision = it.revision, at = System.currentTimeMillis(), kind = "ARCHIVE_OPENED"))
        }
    }

    private suspend fun process(event: CaptureEvent) = gate.withLock {
        when (event) {
            is CaptureEvent.Post -> archive(event)
            is CaptureEvent.Remove -> {
                if (event.reason == 23 && event.key != null) {
                    dao.snapshotsByKey(event.key).forEach { deleteLocked(it) }
                    return@withLock
                }
                val row = dao.snapshot(event.stamp.life) ?: return@withLock
                val config = configuration()
                if (!config.collecting || row.app !in config.managed || row.revision != event.stamp.revision) return@withLock
                val observedKind = removalKind(event.reason, row.result == "REMOVE_REQUESTED" && event.requested)
                val kind = if (event.stamp.observed || observedKind == "SELF_DISMISSED") observedKind else "OTHER_REMOVAL"
                db.withTransaction {
                    dao.event(Observation(life = row.life, revision = row.revision, at = event.at, kind = kind, reason = event.reason))
                    if (row.result == "REMOVE_REQUESTED") dao.put(row.copy(result = if (kind == "SELF_DISMISSED") "REMOVED" else "KEPT"))
                }
            }
        }
    }

    private suspend fun archive(event: CaptureEvent.Post) {
        val sbn = event.notification
        val app = identity(sbn.user, sbn.packageName) ?: return
        val config = configuration()
        if (app.pkg == packageName || !config.collecting || app !in config.managed) return
        if (event.stamp.policyEpoch != event.driver.epoch() || event.captureEpoch != captureEpoch) return
        val n = sbn.notification
        val content = readContent(this, sbn)
        val exception = config.exception(app, content.fields)
        val previous = dao.snapshot(event.stamp.life)
        if (previous?.result == "REMOVED") return
        val appInfo = runCatching { packageManager.getApplicationInfo(app.pkg, 0) }.getOrNull()
        val label = appInfo?.let { packageManager.getApplicationLabel(it).toString() } ?: app.pkg
        var icon: String? = null
        var image: String? = null
        var missing = false
        try {
            try {
                icon = assets.save(appInfo?.let { packageManager.getApplicationIcon(it) } ?: n.smallIcon, 96)
                image = assets.save(content.image, 1024)
            } catch (_: Exception) {
                missing = true
                notice.value = getString(R.string.archive_error)
            }
            val captured = Snapshot(
                event.stamp.life, event.stamp.revision, sbn.key, app.key, label, n.channelId, sbn.groupKey,
                sbn.postTime, event.at, content.title, content.body, content.messages.toString(), content.buttons.toString(),
                content.format, content.progress, content.max, content.indeterminate, icon, image, missing, content.protected,
                exception, config.version, config.exceptionVersion, result = when {
                    missing -> "ASSET_ERROR"
                    content.protected -> "SYSTEM_PROTECTED"
                    exception != null -> "EXCEPTION"
                    else -> "ARCHIVED"
                },
                reminded = previous?.reminded == true, observedFromPost = event.stamp.observed,
                groupConversation = content.groupConversation,
            )
            val row = if (previous?.correctedCategory != null && captured.sameClassificationInput(previous)) {
                captured.copy(category = previous.category, model = previous.model,
                    correctedCategory = previous.correctedCategory, correctedAt = previous.correctedAt)
            } else captured
            db.withTransaction {
                dao.put(row)
                val run = dao.run() ?: LearningRun()
                if (run.firstCapture == 0L) dao.run(run.copy(firstCapture = event.at))
            }
            if (event.driver.epoch() == event.stamp.policyEpoch) actions.put(row.life, row.revision, n.contentIntent, n.actions)
            assets.remove(previous?.icon)
            assets.remove(previous?.image)
            if (!content.protected && exception == null && !missing && row.correctedCategory == null &&
                config.categories.isNotEmpty() &&
                !infer.trySend(Inference(event, row, config)).isSuccess) {
                notice.value = getString(R.string.queue_error)
            }
        } catch (e: Exception) {
            assets.remove(icon)
            assets.remove(image)
            throw e
        }
    }

    private data class Inference(val event: CaptureEvent.Post, val snapshot: Snapshot, val config: Configuration)

    private suspend fun classify(job: Inference) {
        val (event, snapshot, config) = job
        val knownCorrection = gate.withLock {
            val row = dao.snapshot(snapshot.life) ?: return
            if (row.revision != snapshot.revision || row.correctedCategory != null ||
                configuration().version != config.version) return
            learnedCategory(row, config)
        }
        var issue: DecisionIssue? = null
        val classified = if (knownCorrection != null) null else try { models.classify(snapshot, config.categories) }
        catch (e: TimeoutCancellationException) { issue = DecisionIssue.from(e); null }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = DecisionIssue.from(e); null }
        gate.withLock {
            val row = dao.snapshot(snapshot.life)?.takeIf { it.revision == snapshot.revision } ?: return@withLock
            val latest = configuration()
            if (latest.version != config.version) {
                val exception = latest.exception(row.app, row.fields)
                if (row.result == "ARCHIVED") dao.put(row.copy(exceptionId = exception,
                    exceptionVersion = latest.exceptionVersion, result = if (exception == null) "KEPT" else "EXCEPTION"))
                return@withLock
            }
            if (row.correctedCategory != null) return@withLock
            val corrected = learnedCategory(row, latest)
            if (corrected != null) {
                dao.put(row.copy(category = corrected, result = "KEPT_FROM_CORRECTION"))
                return@withLock
            }
            if (knownCorrection != null) {
                dao.put(row.copy(result = "KEPT"))
                return@withLock
            }
            val category = classified?.category
            if (category == null) {
                dao.put(row.copy(category = config.categories.firstOrNull { it.id == OTHER_CATEGORY }?.id,
                    model = classified?.model, result = issue?.name ?: "UNCERTAIN"))
                return@withLock
            }
            val choice = resolve(row.app, category.id, category.action, config.rules, config.paused, row.fields, classified.model)
            val decided = row.copy(category = category.id, model = classified.model, rule = choice.rule,
                result = if (latest.automatic) "KEPT" else "OBSERVED_${choice.action.name}")
            dao.put(decided)
            if (choice.action == Action.KEEP || !row.observedFromPost || System.currentTimeMillis() - event.at > 45_000L ||
                !mayExecute(event.receivedVersion, latest.version, event.driver.current(event), !row.assetsIncomplete,
                    latest.automatic, latest.collecting && row.app in latest.managed, latest.exception(row.app, row.fields))) return@withLock
            when (choice.action) {
                Action.REMOVE -> {
                    dao.put(decided.copy(result = "REMOVE_REQUESTED"))
                    if (!event.driver.execute(event, row, true) { false }) {
                        dao.put(decided.copy(result = "REMOVAL_NOT_CONFIRMED"))
                    } else scope.launch {
                        delay(10_000)
                        gate.withLock {
                            val pending = dao.snapshot(row.life)
                            if (pending?.revision == row.revision && pending.result == "REMOVE_REQUESTED") {
                                dao.put(pending.copy(result = "REMOVAL_NOT_CONFIRMED"))
                            }
                        }
                    }
                }
                Action.REMIND -> if (!row.reminded) {
                    // Reserve before posting so a crash or a later revision cannot send a duplicate.
                    dao.put(decided.copy(reminded = true, result = "REMINDER_REQUESTED"))
                    val sent = event.driver.execute(event, row, false) { reminder(row, false) }
                    dao.put(decided.copy(reminded = sent, result = if (sent) "REMINDED" else "REMINDER_BLOCKED"))
                }
                Action.KEEP -> Unit
            }
        }
    }

    // An exact, scoped correction can supply a label for repeated wording. It never authorizes an action.
    private suspend fun learnedCategory(row: Snapshot, config: Configuration): String? {
        if (!config.learning || row.protected || row.exceptionId != null ||
            !config.collecting || row.app !in config.managed || config.exception(row.app, row.fields) != null) return null
        val cutoff = System.currentTimeMillis() - minOf(30, config.retentionDays) * DAY
        return dao.classificationCorrections(row.identity, row.channel, cutoff).asSequence()
            .filter { it.life != row.life && it.capturedAt >= cutoff && row.sameClassificationInput(it) }
            .mapNotNull { it.correctedCategory }
            .toSet().singleOrNull()
            ?.takeIf { id -> config.categories.any { it.id == id } }
    }

    internal fun reminder(row: Snapshot, replay: Boolean): Boolean = post(
        if (replay) "replay" else "reminder", row.life, row.appLabel,
        listOf(row.title, row.body).filter(String::isNotBlank).joinToString("\n"),
    )

    internal fun ruleNotice() = post("history", "rule-update", getString(R.string.rule_update), getString(R.string.history))

    private fun post(channel: String, tag: String, title: String, body: String): Boolean = runCatching {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, getString(when (channel) {
            "history" -> R.string.history
            "replay" -> R.string.replay
            else -> R.string.reminders
        }), NotificationManager.IMPORTANCE_DEFAULT))
        val permissionDenied = Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (permissionDenied || !manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(channel).importance == NotificationManager.IMPORTANCE_NONE) false
        else {
            val intent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            manager.notify(tag, 1, Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body)).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(intent).setAutoCancel(true).build())
            true
        }
    }.getOrDefault(false)
}

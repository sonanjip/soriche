package io.github.taehunkim.soriche

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import androidx.room.withTransaction
import androidx.work.*
import io.github.taehunkim.ondolsaem.sdk.IdlePreset
import io.github.taehunkim.ondolsaem.sdk.IdleState
import io.github.taehunkim.ondolsaem.sdk.OndolSaemClient
import io.github.taehunkim.soriche.archive.*
import io.github.taehunkim.soriche.capture.*
import io.github.taehunkim.soriche.learning.*
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.settings.DefaultChange
import io.github.taehunkim.soriche.settings.objects
import org.json.JSONArray
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

internal const val DAY = 86_400_000L
internal val SoricheApp.preferences by preferencesDataStore(name = "interface")
/** Time of the last posted removal summary; removals after it are pending. */
internal val digestSince = longPreferencesKey("digest_since")
/** Extra on the summary's intent: open the archive filtered to removed notifications. */
internal const val OPEN_REMOVED = "io.github.taehunkim.soriche.OPEN_REMOVED"
/** Extra on the rule update notification's intent: open the history tab. */
internal const val OPEN_HISTORY = "io.github.taehunkim.soriche.OPEN_HISTORY"

internal fun Context.appLabel(app: AppIdentity, showProfile: Boolean = true): String {
    val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(app.pkg, 0)).toString() }
        .getOrDefault(app.pkg)
    return if (showProfile) getString(R.string.cohort, label, app.profile) else label
}

class SoricheApp : Application() {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val gate = Mutex()
    internal val db by lazy { Room.databaseBuilder(this, ArchiveDatabase::class.java, "archive")
        .addMigrations(archiveMigration1To2, archiveMigration2To3, archiveMigration3To4, archiveMigration4To5, archiveMigration5To6, archiveMigration6To7, archiveMigration7To8).build() }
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
                    // Start the summary cursor at first launch so removals from before this feature are not summarised.
                    if (preferences.data.first()[digestSince] == null) preferences.edit { it[digestSince] = System.currentTimeMillis() }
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
        work.enqueueUniquePeriodicWork("deferred-classification", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DeferredClassificationWorker>(15, TimeUnit.MINUTES)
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
        evidence: String? = null, transform: (Configuration) -> Configuration,
    ): Configuration {
        val requested = transform(old)
        val edited = if (requested.managed != old.managed) requested.copy(
            defaultChanges = requested.defaultChanges.map { it.copy(invalidated = true) }, defaultProposals = emptyList())
            else requested
        if (edited == old) return old
        val exceptionsChanged = edited.keywords != old.keywords
        val next = edited.copy(version = old.version + 1,
            exceptionVersion = old.exceptionVersion + if (exceptionsChanged) 1 else 0)
        db.withTransaction {
            dao.settings(SettingsRow(document = next.json()))
            if (reason != null) {
                // History only stores rule and category settings. Exception settings and pauses live independently.
                val oldHistory = old.historyJson()
                val latest = dao.latestVersion()
                if (dao.version(old.version) == null && (latest == null || latest.configuration != oldHistory)) {
                    dao.version(RuleVersion(old.version, System.currentTimeMillis(), oldHistory, "BASELINE", 0, false))
                }
                dao.version(RuleVersion(next.version, System.currentTimeMillis(), next.historyJson(), reason, affected, unread, evidence))
            }
        }
        if (old.managed != next.managed || old.collecting != next.collecting) captureEpoch++
        admittedPackages = next.admitted()
        policyVersion = next.version
        return next
    }

    // Caller holds gate. Once a different model is observed, old learned defaults require new evidence.
    internal suspend fun invalidateModelDefaults(config: Configuration, model: String): Configuration {
        if (config.defaultChanges.none { !it.invalidated && it.model != model }) return config
        return change(config) { current -> current.copy(
            defaultChanges = current.defaultChanges.map { if (it.model != model) it.copy(invalidated = true) else it },
            defaultProposals = current.defaultProposals.filter { it.model == model }) }
    }

    internal suspend fun observeDecisionModel(model: String) = gate.withLock {
        invalidateModelDefaults(configuration(), model)
    }

    private fun Configuration.historyJson() = Configuration(
        categories = categories,
        classificationRules = classificationRules,
        rules = rules,
        paused = paused,
        defaultChanges = defaultChanges,
    ).json()

    internal suspend fun rollback(version: Long) = gate.withLock {
        val prior = dao.version(version)?.let { Configuration.read(it.configuration) } ?: return@withLock
        change(configuration(), getString(R.string.rollback_reason)) { current ->
            val changedLearned = ((current.rules - prior.rules.toSet()) + (prior.rules - current.rules.toSet()))
                .filter(Rule::learned).map(Rule::scopeKey)
            val changedClassification = ((current.classificationRules - prior.classificationRules.toSet()) +
                (prior.classificationRules - current.classificationRules.toSet()))
                .filter(ClassificationRule::learned).map(ClassificationRule::scopeKey)
            val changedDefaults = ((current.defaultChanges - prior.defaultChanges.toSet()) +
                (prior.defaultChanges - current.defaultChanges.toSet())).map { "category:${it.category}" }
            current.copy(
                categories = prior.categories,
                classificationRules = prior.classificationRules,
                rules = prior.rules,
                defaultChanges = prior.defaultChanges,
                defaultProposals = emptyList(),
                learningBlocked = current.learningBlocked + changedLearned + changedClassification + changedDefaults,
            )
        }
    }

    internal suspend fun reviewDefault(proposal: DefaultChange, accept: Boolean) {
        val model = if (accept) runCatching { models.decisionModel() }.getOrNull() else null
        gate.withLock {
            val config = configuration()
            if (proposal !in config.defaultProposals) return@withLock
            val samples = dao.samples(System.currentTimeMillis() - 30 * DAY).filter { sample ->
                val identity = AppIdentity.parse(sample.identity)
                val fields = listOf(sample.title, sample.body) + JSONArray(sample.conversation).objects().map { it.getString("text") }
                sample.model == model && identity in config.managed && config.exception(identity, fields) == null
            }.distinctBy(Sample::life)
            val valid = model != null && defaultCandidate(config, proposal.category, proposal.action, model, samples, dao.snapshots()) == proposal
            if (accept && valid) {
                val evidence = VersionEvidence(proposal.count, proposal.dismissed, proposal.opened,
                    proposal.supporting.sortedBy(AppIdentity::key)).toJson()
                change(config, getString(R.string.learned_reason), proposal.count, unread = true, evidence = evidence) { current ->
                    current.copy(defaultChanges = current.defaultChanges.filterNot { it.category == proposal.category } +
                            if (proposal.action == proposal.previousAction) emptyList() else listOf(proposal),
                        defaultProposals = current.defaultProposals.filterNot { it.category == proposal.category })
                }
            } else {
                change(config) { current -> current.copy(defaultProposals = current.defaultProposals - proposal) }
                if (accept) notice.value = getString(R.string.default_proposal_expired)
            }
        }
    }

    internal suspend fun prune() {
        val now = System.currentTimeMillis()
        val cutoff = now - configuration().retentionDays * DAY
        dao.expired(cutoff).forEach { deleteLocked(it) }
        dao.pruneEvents(now - 30 * DAY)
        dao.pruneFailures(cutoff)
        dao.pruneLearningLog(cutoff)
        dao.capLearningLog()
    }

    /**
     * Remembers a failed AI task so the settings can show it. Only the error's class and message are kept. Returns the
     * kind, whose [FailureKind.permanent] tells the caller whether retrying with backoff can help.
     */
    internal suspend fun recordFailure(task: String, stage: String, error: Throwable, model: String? = null): FailureKind {
        val kind = FailureKind.from(error)
        val now = System.currentTimeMillis()
        val message = (error.message ?: "").take(200)
        val code = (error as? io.github.taehunkim.ondolsaem.sdk.HostCallException)?.code
        runCatching {
            val last = dao.lastFailure(task, kind.name)
            if (last != null && now - last.at < Failure.MERGE_WINDOW) {
                dao.updateFailure(last.copy(at = now, stage = stage, model = model ?: last.model, message = message, count = last.count + 1))
            } else {
                dao.failure(Failure(at = now, task = task, stage = stage, kind = kind.name, code = code, model = model,
                    message = "${error.javaClass.simpleName}: $message".trim().take(240)))
            }
        }
        return kind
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
            dao.clearFailures()
            dao.clearLearningLog()
            dao.run(LearningRun(cursor = dao.lastEvent()))
            change(configuration()) {
                it.copy(
                    rules = it.rules.filterNot(Rule::learned),
                    classificationRules = it.classificationRules.filterNot(ClassificationRule::learned),
                )
            }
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
            change(configuration(), getString(R.string.feedback_reason)) { current ->
                val learnedClsId = row.classificationRule?.takeIf { id ->
                    current.classificationRules.any { it.id == id && it.learned }
                }
                current.copy(paused = current.paused + listOfNotNull(row.rule, learnedClsId))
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
                if (row.result == "REMOVE_REQUESTED" && kind == "SELF_DISMISSED") maybeDigest()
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
        val searchable = (content.fields + conversationFields(content.messages.toString())).filter(String::isNotBlank)
        val exception = config.exception(app, searchable)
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
                channelName = event.channelName ?: previous?.channelName,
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
                config.categories.isNotEmpty()) {
                if (config.deferClassification && !idle.isIdle(IdlePreset.NORMAL)) {
                    val hasAiClassRule = config.classificationRules.any {
                        it.id !in config.paused && it.aiCondition != null &&
                            it.matchesDeterministic(row.app, row.channel, row.searchableFields)
                    }
                    val detClassRule = if (hasAiClassRule) null else resolveClassificationRule(
                        row.app, row.channel, row.searchableFields,
                        config.classificationRules.filter { it.aiCondition == null },
                        config.categories.map { it.id }.toSet(), config.paused,
                    )
                    val choice = if (detClassRule != null && config.rules.none {
                            it.aiCondition != null && it.matchesDeterministic(row.app, detClassRule.category, row.searchableFields, row.channel)
                        }) {
                        val cat = config.categories.first { it.id == detClassRule.category }
                        resolve(row.app, cat.id, cat.action, config.rules.filter { !it.learned || it.id in config.paused },
                            config.paused, row.searchableFields, channelId = row.channel)
                            .takeIf { !it.rule.startsWith("category:") || cat.action != Action.KEEP }
                    } else {
                        categoryIndependentManualChoice(row.app, config.categories, config.rules, config.paused, row.searchableFields, row.channel)
                    }
                    if (choice == null) dao.put(row.copy(result = "AI_PENDING", aiPending = true))
                    else executeChoice(
                        event,
                        row.copy(
                            category = detClassRule?.category,
                            classificationRule = detClassRule?.id,
                            aiPending = detClassRule == null,
                        ),
                        config,
                        choice,
                    )
                } else if (!infer.trySend(Inference(event, row, config)).isSuccess) {
                    notice.value = getString(R.string.queue_error)
                }
            }
        } catch (e: Exception) {
            assets.remove(icon)
            assets.remove(image)
            throw e
        }
    }

    private data class Inference(val event: CaptureEvent.Post, val snapshot: Snapshot, val config: Configuration)

    private fun candidateAiConditions(snapshot: Snapshot, config: Configuration): List<String> {
        val validCategoryIds = config.categories.map { it.id }.toSet()
        val fromClassification = config.classificationRules
            .filter {
                it.id !in config.paused && it.category in validCategoryIds && it.aiCondition != null &&
                    it.matchesDeterministic(snapshot.app, snapshot.channel, snapshot.searchableFields)
            }
            .mapNotNull { it.aiCondition }
        val fromActionRules = config.rules
            .filter {
                it.aiCondition != null &&
                    (it.app == null || it.app == snapshot.app) &&
                    (it.channel == null || it.channel == snapshot.channel) &&
                    (it.contains == null || Keyword(it.id, it.contains).matches(snapshot.app, snapshot.searchableFields))
            }
            .mapNotNull { it.aiCondition }
        return (fromClassification + fromActionRules).distinctBy(::normalized)
    }

    private suspend fun classify(job: Inference) {
        val (event, snapshot, config) = job
        val validCategoryIds = config.categories.map { it.id }.toSet()
        val aiConditions = candidateAiConditions(snapshot, config)
        val deterministicClassRule = if (aiConditions.isEmpty()) {
            resolveClassificationRule(
                snapshot.app, snapshot.channel, snapshot.searchableFields,
                config.classificationRules.filter { it.aiCondition == null },
                validCategoryIds, config.paused,
            )
        } else null

        val knownCorrection = gate.withLock {
            val row = dao.snapshot(snapshot.life) ?: return
            if (row.revision != snapshot.revision || row.correctedCategory != null ||
                configuration().version != config.version) return
            if (config.deferClassification && !idle.isIdle(IdlePreset.NORMAL)) {
                dao.put(row.copy(result = "AI_PENDING", aiPending = true))
                return
            }
            if (deterministicClassRule == null && config.classificationRules.none {
                    it.id !in config.paused && it.category in validCategoryIds &&
                        it.matchesDeterministic(row.app, row.channel, row.searchableFields)
                }) learnedCategory(row, config) else null
        }

        var issue: DecisionIssue? = null
        var idleInterrupted = false
        val activeModelForDeterministic = if (deterministicClassRule != null) {
            runCatching { models.decisionModel() }.getOrNull()
        } else null
        val evaluated = if (deterministicClassRule != null || knownCorrection != null) null else try {
            if (config.deferClassification) coroutineScope {
                val work = async { models.evaluate(snapshot, config.categories, aiConditions) }
                val watcher = launch {
                    while (work.isActive) {
                        if (!idle.isIdle(IdlePreset.NORMAL)) { work.cancel(); break }
                        delay(1_000)
                    }
                }
                try { work.await() } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    idleInterrupted = true
                    null
                } finally { watcher.cancel() }
            } else models.evaluate(snapshot, config.categories, aiConditions)
        }
        catch (e: TimeoutCancellationException) { issue = DecisionIssue.from(e); recordFailure(Failure.CLASSIFY, "EVALUATE", e); null }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = DecisionIssue.from(e); recordFailure(Failure.CLASSIFY, "EVALUATE", e); null }

        gate.withLock {
            val row = dao.snapshot(snapshot.life)?.takeIf { it.revision == snapshot.revision } ?: return@withLock
            val observedModel = evaluated?.model ?: activeModelForDeterministic
            val latest = observedModel?.let { invalidateModelDefaults(configuration(), it) } ?: configuration()
            if (latest.version != config.version) {
                val exception = latest.exception(row.app, row.searchableFields)
                if (row.result == "ARCHIVED") dao.put(row.copy(exceptionId = exception,
                    exceptionVersion = latest.exceptionVersion, result = if (exception == null) "KEPT" else "EXCEPTION"))
                return@withLock
            }
            if (row.correctedCategory != null) return@withLock
            if (config.deferClassification && (idleInterrupted || !idle.isIdle(IdlePreset.NORMAL))) {
                dao.put(row.copy(result = "AI_PENDING", aiPending = true))
                return@withLock
            }
            val latestValidCategoryIds = latest.categories.map { it.id }.toSet()
            val conditionScores = evaluated?.conditionScores.orEmpty()
            val matchedAi = conditionScores.filterValues { it >= AI_CONDITION_MIN_SCORE }.keys
            val matchedClassRule = deterministicClassRule ?: resolveClassificationRule(
                row.app, row.channel, row.searchableFields, latest.classificationRules,
                latestValidCategoryIds, latest.paused, observedModel, conditionScores,
            )
            if (matchedClassRule != null) {
                val chosenCategory = latest.categories.first { it.id == matchedClassRule.category }
                val fallback = if (observedModel != null) latest.defaultAction(chosenCategory, observedModel) else chosenCategory.action
                val choice = resolve(
                    row.app, chosenCategory.id, fallback, latest.rules, latest.paused,
                    row.searchableFields, observedModel, row.channel, matchedAi,
                )
                executeChoice(
                    event,
                    row.copy(category = chosenCategory.id, classificationRule = matchedClassRule.id, model = observedModel),
                    latest,
                    choice,
                )
                return@withLock
            }
            val corrected = learnedCategory(row, latest)
            if (corrected != null) {
                dao.put(row.copy(category = corrected, result = "KEPT_FROM_CORRECTION"))
                return@withLock
            }
            if (knownCorrection != null) {
                dao.put(row.copy(result = "KEPT"))
                return@withLock
            }
            val category = evaluated?.category
            if (category == null) {
                dao.put(row.copy(category = config.categories.firstOrNull { it.id == OTHER_CATEGORY }?.id,
                    model = evaluated?.model, result = issue?.name ?: "UNCERTAIN"))
                return@withLock
            }
            val choice = resolve(
                row.app, category.id, config.defaultAction(category, evaluated.model), config.rules, config.paused,
                row.searchableFields, evaluated.model, row.channel, matchedAi,
            )
            executeChoice(event, row.copy(category = category.id, model = evaluated.model), latest, choice)
        }
    }

    // The caller holds gate, which fences policy edits and feedback through the final action.
    private suspend fun executeChoice(event: CaptureEvent.Post, row: Snapshot, config: Configuration, choice: Choice) {
        val decided = row.copy(rule = choice.rule, result = if (config.automatic) "KEPT" else "OBSERVED_${choice.action.name}")
        dao.put(decided)
        if (choice.action == Action.KEEP || !row.observedFromPost || System.currentTimeMillis() - event.at > 45_000L ||
            !mayExecute(event.receivedVersion, config.version, event.driver.current(event), !row.assetsIncomplete,
                config.automatic, config.collecting && row.app in config.managed, config.exception(row.app, row.searchableFields))) return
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
                dao.put(decided.copy(reminded = true, result = "REMINDER_REQUESTED"))
                val sent = event.driver.execute(event, row, false) { reminder(row, false) }
                dao.put(decided.copy(reminded = sent, result = if (sent) "REMINDED" else "REMINDER_BLOCKED"))
            }
            Action.KEEP -> Unit
        }
    }

    /** Classify archived pending entries only; delayed work never acts on a live notification. */
    internal suspend fun classifyDeferred(isIdle: () -> Boolean) {
        val pending = gate.withLock { dao.snapshots().filter(Snapshot::aiPending) }
        for (snapshot in pending) {
            if (!isIdle()) return
            val config = gate.withLock {
                val current = dao.snapshot(snapshot.life)
                val settings = configuration()
                if (current?.revision != snapshot.revision || !current.aiPending) return@withLock null
                if (!settings.collecting || current.app !in settings.managed || current.protected ||
                    settings.exception(current.app, current.searchableFields) != null || current.correctedCategory != null) {
                    val exception = settings.exception(current.app, current.searchableFields)
                    dao.put(current.copy(aiPending = false, exceptionId = exception ?: current.exceptionId,
                        result = if (current.result == "AI_PENDING") if (exception != null) "EXCEPTION" else "KEPT" else current.result))
                    return@withLock null
                }
                settings
            } ?: continue
            val validCategoryIds = config.categories.map { it.id }.toSet()
            val aiConditions = candidateAiConditions(snapshot, config)
            val detClassRule = if (aiConditions.none { cond ->
                    config.classificationRules.any { it.aiCondition != null && normalized(it.aiCondition) == normalized(cond) }
                }) {
                resolveClassificationRule(
                    snapshot.app, snapshot.channel, snapshot.searchableFields,
                    config.classificationRules.filter { it.aiCondition == null },
                    validCategoryIds, config.paused,
                )
            } else null
            val correction = if (detClassRule == null && aiConditions.isEmpty()) {
                gate.withLock { learnedCategory(snapshot, config) }
            } else null
            val activeModelForDet = if (detClassRule != null) runCatching { models.decisionModel() }.getOrNull() else null
            val evaluated = if (detClassRule == null && correction == null) {
                models.evaluate(snapshot, config.categories, aiConditions)
            } else null
            gate.withLock {
                val current = dao.snapshot(snapshot.life) ?: return@withLock
                val observedModel = evaluated?.model ?: activeModelForDet
                val latest = observedModel?.let { invalidateModelDefaults(configuration(), it) } ?: configuration()
                if (!isIdle() || current.revision != snapshot.revision || !current.aiPending ||
                    latest.version != config.version || current.correctedCategory != null) return@withLock
                if (latest.exception(current.app, current.searchableFields) != null || !latest.collecting || current.app !in latest.managed) {
                    dao.put(current.copy(aiPending = false, result = if (current.result == "AI_PENDING") "KEPT" else current.result))
                    return@withLock
                }
                val matchedClassRule = detClassRule ?: resolveClassificationRule(
                    current.app, current.channel, current.searchableFields, latest.classificationRules,
                    latest.categories.map { it.id }.toSet(), latest.paused, observedModel, evaluated?.conditionScores.orEmpty(),
                )
                val chosenCategoryId = matchedClassRule?.category ?: correction ?: evaluated?.category?.id
                val result = if (current.result != "AI_PENDING") current.result
                    else if (chosenCategoryId == null) "UNCERTAIN" else "AI_CLASSIFIED"
                dao.put(current.copy(
                    category = chosenCategoryId ?: OTHER_CATEGORY,
                    classificationRule = matchedClassRule?.id,
                    model = observedModel,
                    aiPending = false,
                    result = result,
                ))
            }
        }
    }

    // An exact, scoped correction can supply a label for repeated wording. It never authorizes an action.
    private suspend fun learnedCategory(row: Snapshot, config: Configuration): String? {
        if (!config.learning || row.protected || row.exceptionId != null ||
            !config.collecting || row.app !in config.managed || config.exception(row.app, row.searchableFields) != null) return null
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

    internal fun ruleNotice(summaryLines: List<String> = emptyList()): Boolean {
        val title = getString(R.string.rule_update)
        val body = summaryLines.firstOrNull() ?: getString(R.string.history)
        val style = if (summaryLines.size > 1) {
            Notification.InboxStyle().setBigContentTitle(title).also { inbox -> summaryLines.forEach(inbox::addLine) }
        } else {
            Notification.BigTextStyle().bigText(body)
        }
        val open = Intent(this, MainActivity::class.java).putExtra(OPEN_HISTORY, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return post("history", "rule-update", title, body, style = style, publicTitle = title, open = open)
    }

    /** Caller holds [gate]. Posts a removal summary when one is due; the cursor moves only when it was shown. */
    internal suspend fun maybeDigest(now: Long = System.currentTimeMillis()) {
        val config = configuration()
        if (!config.digest) return
        val since = preferences.data.first()[digestSince] ?: run {
            preferences.edit { it[digestSince] = now }
            return
        }
        val removed = dao.removedSince(since)
        if (!digestDue(removed.size, since, now, config.digestCount, config.digestHours)) return
        if (postDigest(removed, config)) preferences.edit { it[digestSince] = now }
    }

    private fun postDigest(removed: List<Snapshot>, config: Configuration): Boolean {
        val names = config.categories.map { it.localizedDefaults(this) }.associate { it.id to it.name }
        val groups = removed.groupBy { it.appLabel to names[it.displayCategory] }.entries.sortedByDescending { it.value.size }
        val counts = groups.take(4).map { (key, rows) ->
            getString(R.string.digest_group, listOfNotNull(key.first, key.second).joinToString(" · "), rows.size)
        } + listOfNotNull(groups.size.minus(4).takeIf { it > 0 }?.let { getString(R.string.digest_more, it) })
        val lines = counts + removed.take(3).map { it.title.ifBlank { it.body }.ifBlank { it.appLabel } }
        val title = resources.getQuantityString(R.plurals.digest_title, removed.size, removed.size)
        val open = Intent(this, MainActivity::class.java).putExtra(OPEN_REMOVED, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Collapsed: the counts only. Expanded: counts and the latest titles, one per line.
        return post("digest", "removal-digest", title, counts.joinToString(", "),
            style = Notification.InboxStyle().setBigContentTitle(title).also { style -> lines.forEach(style::addLine) },
            publicTitle = title, open = open)
    }

    private fun post(
        channel: String, tag: String, title: String, body: String,
        style: Notification.Style = Notification.BigTextStyle().bigText(body),
        publicTitle: String? = null, open: Intent = Intent(this, MainActivity::class.java),
    ): Boolean = runCatching {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, getString(when (channel) {
            "history" -> R.string.history
            "replay" -> R.string.replay
            "digest" -> R.string.digest_channel
            else -> R.string.reminders
        }), if (channel == "digest") NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_DEFAULT))
        val permissionDenied = Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (permissionDenied || !manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(channel).importance == NotificationManager.IMPORTANCE_NONE) false
        else {
            val intent = PendingIntent.getActivity(this, tag.hashCode(), open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val public = publicTitle?.let {
                Notification.Builder(this, channel).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(it).build()
            }
            manager.notify(tag, 1, Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body)
                .setStyle(style).setVisibility(Notification.VISIBILITY_PRIVATE)
                .apply { public?.let(::setPublicVersion) }
                .setContentIntent(intent).setAutoCancel(true).build())
            true
        }
    }.getOrDefault(false)
}

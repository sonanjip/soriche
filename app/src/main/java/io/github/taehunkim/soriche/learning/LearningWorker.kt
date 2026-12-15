package io.github.taehunkim.soriche.learning

import android.content.Context
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.taehunkim.ondolsaem.sdk.IdlePreset
import io.github.taehunkim.soriche.DAY
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.SoricheApp
import io.github.taehunkim.soriche.appLabel
import io.github.taehunkim.soriche.archive.*
import io.github.taehunkim.soriche.localizedDefaults
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.ui.label
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class RetentionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SoricheApp
        return try {
            app.gate.withLock {
                app.prune()
                app.maybeDigest()
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

class DeferredClassificationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SoricheApp
        return try {
            coroutineScope {
                val work = async { app.classifyDeferred { app.idle.isIdle(IdlePreset.NORMAL) } }
                val watcher = launch {
                    while (work.isActive) {
                        if (!app.idle.isIdle(IdlePreset.NORMAL)) { work.cancel(); break }
                        delay(1_000)
                    }
                }
                try { work.await() } catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
                finally { watcher.cancel() }
            }
            Result.success()
        } catch (e: TimeoutCancellationException) {
            app.recordFailure(Failure.DEFERRED, "CLASSIFY", e)
            Result.retry()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (app.recordFailure(Failure.DEFERRED, "CLASSIFY", e).permanent) Result.success() else Result.retry()
        }
    }
}

class LearningWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app get() = applicationContext as SoricheApp
    private val dao get() = app.dao
    override suspend fun doWork(): Result = runWhenIdle { app.idle.isIdle(IdlePreset.NORMAL) }

    internal suspend fun runWhenIdle(force: Boolean = false, idle: () -> Boolean): Result {
        if (!force && (!idle() || !app.configuration().learning)) return Result.success()
        return try {
            coroutineScope {
                val learning = async { learn(idle) }
                val watcher = launch {
                    while (learning.isActive) {
                        if (!idle() || !app.configuration().learning) {
                            learning.cancel()
                            break
                        }
                        delay(1_000)
                    }
                }
                try { learning.await() }
                catch (e: TimeoutCancellationException) { throw e }
                catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
                finally { watcher.cancel() }
            }
            Result.success()
        } catch (e: TimeoutCancellationException) {
            fail(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(e)
        }
    }

    /** Set when [learn] ends without a pass because there was nothing to learn from (for a pass the user started). */
    @Volatile private var skip: String? = null
    @Volatile private var manual = false

    /** Saves the result of a finished pass and adds it to the learning log, also when nothing changed. */
    private suspend fun finishRun(run: LearningRun) {
        dao.run(run)
        dao.learningLog(LearningLog(at = System.currentTimeMillis(), status = run.status, summary = run.proposal,
            model = run.model, manual = manual))
        app.dao.capLearningLog()
    }

    /** The "Learn now" button: a pass without the idle and charging conditions. Tells the user what came of it. */
    internal suspend fun runNow(): Result {
        manual = true
        skip = null
        val before = dao.run()
        val result = if (app.configuration().learning) runWhenIdle(force = true) { true }
            else Result.success().also { skip = "SKIPPED_DISABLED" }
        val status = skip
        val after = dao.run()
        app.notice.value = when {
            result == Result.retry() -> applicationContext.getString(R.string.learn_now_failed)
            status != null -> {
                dao.learningLog(LearningLog(at = System.currentTimeMillis(), status = status, summary = "", model = "", manual = true))
                applicationContext.getString(when (status) {
                    "SKIPPED_DISABLED" -> R.string.learn_now_disabled
                    "SKIPPED_EARLY" -> R.string.learn_now_early
                    else -> R.string.learn_now_not_enough
                })
            }
            after == null || after == before -> applicationContext.getString(R.string.learn_now_interrupted)
            else -> applicationContext.getString(when (after.status) {
                "APPLIED" -> R.string.run_applied
                "REJECTED" -> R.string.run_rejected
                "SUGGESTED" -> R.string.run_suggested
                else -> R.string.run_unchanged
            })
        }
        return result
    }

    /** The step of [learn] in progress, so that a failure says where it happened. */
    @Volatile private var stage = "MODEL"

    /** A permanent failure (e.g. the prompt is too long for the model) is noted and tried again next period, without backoff. */
    private suspend fun fail(e: Exception): Result {
        android.util.Log.w("Learning", "learning failed at $stage", e)
        return if (app.recordFailure(Failure.LEARNING, stage, e).permanent) Result.success() else Result.retry()
    }

    private data class ClassificationTask(
        val identity: String,
        val targetCategory: String,
        val cursorTime: Long,
        val correctedRows: List<Snapshot>,
        val otherAppRows: List<Snapshot>,
        val deterministicCandidates: List<ClassificationCandidate>,
    )

    private data class Batch(
        val config: Configuration,
        val run: LearningRun,
        val groups: Map<Pair<String, String>, List<Sample>>,
        val corrections: List<Snapshot>,
        val classificationCorrections: List<Snapshot>,
        val classificationTask: ClassificationTask? = null,
    )

    private suspend fun learn(idle: () -> Boolean) {
        val now = System.currentTimeMillis()
        stage = "MODEL"
        val decisionModel = withTimeout(15_000) { app.models.decisionModel() }
        val batch = app.gate.withLock {
            val config = app.invalidateModelDefaults(app.configuration(), decisionModel)
            val run = dao.run() ?: return
            if (!config.learning) { skip = "SKIPPED_DISABLED"; return }
            if (!idle()) return
            if (run.firstCapture == 0L || now - run.firstCapture < DAY) { skip = "SKIPPED_EARLY"; return }
            val rows = eligible(config, decisionModel, now)
            val processed = JSONObject(run.processed)
            fun fresh(sample: Sample) = sample.id > maxOf(run.cursor, processed.optLong(scopeKey(sample.identity, sample.category)))
            fun select(boundary: Long) = rows.filter { it.id <= boundary }.groupBy { it.identity to it.category }
                .filterValues { history -> history.count(::fresh) >= 20 }
                .minByOrNull { (_, history) -> history.first(::fresh).id }
            // Retry an interrupted batch at its original boundary, then include newer events if it is no longer eligible.
            var boundary = run.boundary.takeIf { it > run.cursor } ?: dao.lastEvent()
            var selected = select(boundary)
            if (selected == null) {
                boundary = dao.lastEvent()
                selected = select(boundary)
            }
            val cutoff = now - minOf(30, config.retentionDays) * DAY
            val allSnapshots = dao.snapshots()
            val validCategoryIds = config.categories.map { it.id }.toSet()
            val recentCorrections = dao.recentClassificationCorrections(cutoff).filter { row ->
                row.capturedAt >= cutoff && row.app in config.managed &&
                    config.exception(row.app, row.searchableFields) == null &&
                    row.correctedCategory in validCategoryIds
            }
            if (selected == null) {
                val clsTarget = selectClassificationTask(config, recentCorrections, allSnapshots, processed)
                    ?: run { skip = "SKIPPED_NOT_ENOUGH"; return }
                val pending = run.copy(boundary = boundary, status = "RUNNING", proposal = "")
                dao.run(pending)
                return@withLock Batch(config, pending, emptyMap(), emptyList(), recentCorrections.take(8), clsTarget)
            }
            val pending = run.copy(boundary = boundary, status = "RUNNING", proposal = "")
            dao.run(pending)
            val corrections = allSnapshots.asSequence().filter { row ->
                row.feedback && row.app in config.managed && row.exceptionId == null && !row.protected &&
                    config.exception(row.app, row.searchableFields) == null
            }.sortedByDescending(Snapshot::capturedAt).take(8).toList()
            val classificationCorrections = recentCorrections.filter { it.identity == selected.key.first }.take(8)
            Batch(config, pending, mapOf(selected.toPair()), corrections, classificationCorrections)
        }

        stage = "PROPOSE"
        val (model, output) = app.models.propose(prompt(batch))
        val proposal = Proposal.parse(output)

        // If the proposal uses an AI semantic condition, score all historical items of that app outside the DB lock.
        val scoredCondition: Pair<Set<String>, Set<String>>? = if (proposal?.aiCondition != null) {
            val entries = app.gate.withLock {
                val byLife = linkedMapOf<String, String>()
                dao.snapshots().filter { it.identity == proposal.identity }.forEach { row ->
                    byLife[row.life] = row.classificationPremise
                }
                eligible(batch.config, decisionModel, System.currentTimeMillis())
                    .filter { it.identity == proposal.identity }
                    .forEach { sample ->
                        if (sample.life !in byLife) byLife[sample.life] = sample.classificationPremise
                    }
                byLife.entries.map { it.key to it.value }
            }
            stage = "CONDITION"
            val (scoredModel, scores) = app.models.scoreCondition(entries.map { it.second }, proposal.aiCondition)
            if (scoredModel != decisionModel || scores.size != entries.size) null
            else {
                val evaluatedLives = entries.mapTo(mutableSetOf()) { it.first }
                val matchedLives = entries.indices
                    .filter { scores[it] >= AI_CONDITION_MIN_SCORE }
                    .mapTo(mutableSetOf()) { entries[it].first }
                evaluatedLives to matchedLives
            }
        } else null

        stage = "VALIDATE"
        val latestModel = withTimeout(15_000) { app.models.decisionModel() }
        var updated = false
        val noticeLines = mutableListOf<String>()
        app.gate.withLock {
            val config = app.configuration()
            if (!idle() || !config.learning || config.version != batch.config.version || latestModel != decisionModel ||
                dao.run() != batch.run) return
            if (batch.classificationCorrections.any { exemplar ->
                    val current = dao.snapshot(exemplar.life)
                    current?.correctedAt != exemplar.correctedAt || current?.correctedCategory != exemplar.correctedCategory
                }) return
            if (proposal?.aiCondition != null && scoredCondition == null) return
            val evaluatedLives = scoredCondition?.first
            val aiMatchedLives = scoredCondition?.second

            if (batch.classificationTask != null) {
                val task = batch.classificationTask
                if (task.correctedRows.any { exemplar ->
                        val current = dao.snapshot(exemplar.life)
                        current?.correctedAt != exemplar.correctedAt || current?.correctedCategory != exemplar.correctedCategory
                    }) return
                if (evaluatedLives != null && dao.snapshots().any { it.identity == task.identity && it.life !in evaluatedLives }) return
                val processed = JSONObject(batch.run.processed)
                processed.put(classificationCursorKey(task.identity, task.targetCategory), task.cursorTime)
                val validCls = if (proposal != null && proposal.kind == ProposalKind.CLASSIFY &&
                    proposal.identity == task.identity && proposal.category == task.targetCategory
                ) {
                    validateClassification(proposal, config, latestModel, aiMatchedLives)
                } else null
                var summary: LearningSummary? = proposal?.takeIf {
                    it.kind == ProposalKind.CLASSIFY && it.identity == task.identity && it.category == task.targetCategory
                }?.let { p ->
                    LearningSummary(
                        identity = p.identity,
                        category = p.category,
                        action = Action.KEEP,
                        outcome = LearningOutcome.SUGGESTED,
                        count = p.count,
                        model = latestModel,
                        channel = p.channel,
                        contains = p.contains,
                        aiCondition = p.aiCondition,
                    )
                }
                val nextRun = batch.run.copy(
                    boundary = 0,
                    model = model,
                    processed = processed.toString(),
                    status = when {
                        proposal == null || proposal.kind != ProposalKind.CLASSIFY -> "REJECTED"
                        validCls == null -> "SUGGESTED"
                        else -> "APPLIED"
                    },
                )
                app.db.withTransaction {
                    if (!idle()) return@withTransaction
                    if (validCls != null) {
                        val existing = config.classificationRules.firstOrNull { it.id == validCls.id }
                        val sameAsExisting = existing != null &&
                            existing.category == validCls.category &&
                            existing.channel == validCls.channel &&
                            existing.contains == validCls.contains &&
                            existing.aiCondition == validCls.aiCondition &&
                            existing.model == validCls.model
                        val outcome = when {
                            sameAsExisting -> LearningOutcome.UNCHANGED
                            existing == null -> LearningOutcome.CLASSIFICATION_ADDED
                            else -> LearningOutcome.CLASSIFICATION_UPDATED
                        }
                        val evCount = validCls.evidenceCount ?: proposal!!.count
                        val clsEvidence = VersionEvidence(evCount, 0, 0).toJson()
                        val next = if (outcome == LearningOutcome.UNCHANGED) config else {
                            app.change(config, applicationContext.getString(R.string.learned_classification_reason),
                                evCount, unread = true, evidence = clsEvidence) { current ->
                                current.copy(classificationRules = current.classificationRules.filterNot { it.id == validCls.id } + validCls)
                            }
                        }
                        updated = next != config
                        if (updated) {
                            val category = config.categories.first { it.id == validCls.category }
                            val categoryLabel = category.localizedDefaults(applicationContext).name
                            val identity = AppIdentity.parse(task.identity)
                            val appName = applicationContext.appLabel(identity, next.managed.count { it.pkg == identity.pkg } > 1)
                            val conditionDesc = listOfNotNull(
                                validCls.channelName ?: validCls.channel,
                                validCls.contains,
                                validCls.aiCondition,
                            ).joinToString(" · ")
                            noticeLines += applicationContext.getString(
                                R.string.rule_notice_classification,
                                appName,
                                conditionDesc,
                                categoryLabel,
                                evCount,
                            )
                        }
                        summary = LearningSummary(
                            identity = task.identity,
                            category = validCls.category,
                            action = Action.KEEP,
                            outcome = outcome,
                            count = evCount,
                            model = latestModel,
                            channel = validCls.channel,
                            channelName = validCls.channelName,
                            contains = validCls.contains,
                            aiCondition = validCls.aiCondition,
                        )
                    }
                    val persisted = nextRun.copy(proposal = summary?.toJson().orEmpty())
                    finishRun(if (validCls != null && !updated) persisted.copy(status = "UNCHANGED") else persisted)
                }
                if (updated) app.ruleNotice(noticeLines)
                return@withLock
            }

            // Standard or sub-scoped ACTION batch.
            val rows = eligible(config, latestModel, System.currentTimeMillis())
            if (proposal != null && evaluatedLives != null) {
                val unscoredSample = rows.any { it.identity == proposal.identity && it.life !in evaluatedLives }
                val unscoredSnapshot = dao.snapshots().any { it.identity == proposal.identity && it.life !in evaluatedLives }
                if (unscoredSample || unscoredSnapshot) return
            }
            val shown = proposal?.takeIf { it.kind == ProposalKind.ACTION }?.let { batch.groups[it.identity to it.category] }
            val freshGroup = proposal?.takeIf { it.kind == ProposalKind.ACTION }?.let { p ->
                rows.filter { it.id <= batch.run.boundary && it.identity == p.identity && it.category == p.category }
            }
            val sameEvidence = shown?.map(Sample::id) == freshGroup?.map(Sample::id)
            val decision = if (proposal != null && shown != null && sameEvidence) {
                validate(proposal, config, rows, latestModel, aiMatchedLives)
            } else null
            val processed = JSONObject(batch.run.processed)
            val group = batch.groups.entries.single()
            processed.put(scopeKey(group.key.first, group.key.second), group.value.last().id)
            val retained = rows.map { scopeKey(it.identity, it.category) }.toSet() +
                processed.keys().asSequence().filter { it.startsWith("classify:") }.toSet()
            processed.keys().asSequence().toList().filterNot { it in retained }.forEach(processed::remove)

            val matchedShown = if (proposal != null && shown != null) {
                shown.filter { it.matchesProposalScope(proposal, aiMatchedLives) }
            } else emptyList()

            var summary: LearningSummary? = proposal?.takeIf { shown != null }?.let { p ->
                val scopeRows = matchedShown.ifEmpty { shown!! }
                LearningSummary(
                    identity = p.identity,
                    category = p.category,
                    action = p.action,
                    outcome = LearningOutcome.SUGGESTED,
                    count = if (p.aiCondition != null && matchedShown.isNotEmpty()) matchedShown.size else p.count,
                    dismissed = scopeRows.count { it.kind == "USER_DISMISSED" },
                    opened = scopeRows.count { it.kind == "CLICK_REMOVED" },
                    model = latestModel,
                    channel = p.channel,
                    channelName = scopeRows.firstNotNullOfOrNull { it.channelName?.takeIf(String::isNotBlank) },
                    contains = p.contains,
                    aiCondition = p.aiCondition,
                )
            }
            val nextRun = batch.run.copy(boundary = 0, model = model, processed = processed.toString(),
                status = when {
                    proposal == null || shown == null -> "REJECTED"
                    decision == null -> "SUGGESTED"
                    else -> "APPLIED"
                })
            app.db.withTransaction {
                if (!idle()) return@withTransaction
                if (decision != null) {
                    val existing = config.rules.firstOrNull { it.id == decision.id }
                    val category = config.categories.first { it.id == decision.category }
                    val currentDefault = config.defaultAction(category, latestModel)
                    // For a sub-scoped rule, compare against the broader effective action when no sub-rule exists.
                    val fallbackWithoutThis = if (decision.isCategoryWide) currentDefault else {
                        config.rules.firstOrNull {
                            it.id != decision.id && it.isCategoryWide && it.app == decision.app && it.category == decision.category &&
                                it.id !in config.paused && (!it.learned || it.model == latestModel)
                        }?.action ?: currentDefault
                    }
                    val matchesFallback = decision.action == fallbackWithoutThis
                    val evCount = decision.evidenceCount ?: proposal!!.count
                    val evDismissed = decision.dismissedCount ?: matchedShown.count { it.kind == "USER_DISMISSED" }
                    val evOpened = decision.openedCount ?: matchedShown.count { it.kind == "CLICK_REMOVED" }
                    val ruleEvidence = VersionEvidence(evCount, evDismissed, evOpened).toJson()
                    val outcome = when {
                        matchesFallback && existing == null -> LearningOutcome.UNCHANGED
                        !matchesFallback && existing != null && existing.action == decision.action && existing.model == decision.model -> LearningOutcome.UNCHANGED
                        matchesFallback && existing != null -> LearningOutcome.RULE_REMOVED_MATCHED_DEFAULT
                        existing == null -> LearningOutcome.RULE_ADDED
                        existing.action != decision.action -> LearningOutcome.RULE_UPDATED
                        else -> LearningOutcome.RULE_MODEL_UPDATED
                    }
                    val next = if (outcome == LearningOutcome.UNCHANGED) config
                    else {
                        val reason = applicationContext.getString(
                            if (outcome == LearningOutcome.RULE_REMOVED_MATCHED_DEFAULT) R.string.learned_removed_reason
                            else R.string.learned_reason,
                        )
                        app.change(config, reason, evCount, unread = true, evidence = ruleEvidence) { current ->
                            current.copy(rules = current.rules.filterNot { it.id == decision.id } + if (matchesFallback) emptyList() else listOf(decision))
                        }
                    }
                    val ruleUpdated = next != config
                    updated = ruleUpdated
                    val categoryLabel = category.localizedDefaults(applicationContext).name
                    val scopeTargetLabel = listOfNotNull(
                        categoryLabel,
                        decision.channelName ?: decision.channel,
                        decision.contains,
                        decision.aiCondition,
                    ).joinToString(" · ")
                    val identity = AppIdentity.parse(proposal!!.identity)
                    val appName = applicationContext.appLabel(identity, next.managed.count { it.pkg == identity.pkg } > 1)
                    if (ruleUpdated) {
                        noticeLines += when (outcome) {
                            LearningOutcome.RULE_ADDED -> applicationContext.getString(
                                R.string.rule_notice_added, appName, scopeTargetLabel,
                                applicationContext.getString(decision.action.label), evCount,
                            )
                            LearningOutcome.RULE_UPDATED -> applicationContext.getString(
                                R.string.rule_notice_updated, appName, scopeTargetLabel,
                                applicationContext.getString(existing!!.action.label),
                                applicationContext.getString(decision.action.label), evCount,
                            )
                            LearningOutcome.RULE_MODEL_UPDATED -> applicationContext.getString(
                                R.string.rule_notice_model_updated, appName, scopeTargetLabel,
                                applicationContext.getString(decision.action.label), evCount,
                            )
                            LearningOutcome.RULE_REMOVED_MATCHED_DEFAULT -> applicationContext.getString(
                                R.string.rule_notice_removed_default, appName, scopeTargetLabel,
                                applicationContext.getString(existing!!.action.label),
                                applicationContext.getString(fallbackWithoutThis.label), evCount,
                            )
                            else -> ""
                        }.takeIf(String::isNotBlank)?.let(::listOf).orEmpty()
                    }
                    var defaultOutcome: DefaultOutcome? = null
                    val candidate = if (decision.isCategoryWide) {
                        defaultCandidate(next, decision.category!!, decision.action, latestModel, rows, dao.snapshots())
                    } else null
                    if (candidate != null && next.defaultChanges.none { it.category == candidate.category && it.action == candidate.action && !it.invalidated && it.model == candidate.model && it.managed == candidate.managed && it.previousAction == candidate.previousAction }) {
                        val reverted = candidate.action == candidate.previousAction
                        if (next.autoApplyDefaults) {
                            val defaultEvidence = VersionEvidence(
                                candidate.count, candidate.dismissed, candidate.opened,
                                candidate.supporting.sortedBy(AppIdentity::key),
                            ).toJson()
                            val applied = app.change(next, applicationContext.getString(R.string.learned_reason),
                                candidate.count, unread = true, evidence = defaultEvidence) {
                                it.copy(defaultChanges = it.defaultChanges.filterNot { old -> old.category == candidate.category } +
                                    if (reverted) emptyList() else listOf(candidate),
                                    defaultProposals = it.defaultProposals.filterNot { old -> old.category == candidate.category })
                            }
                            if (applied != next) {
                                updated = true
                                defaultOutcome = DefaultOutcome(
                                    candidate.category, candidate.fromAction, candidate.action,
                                    applied = true, reverted = reverted, count = candidate.count,
                                    dismissed = candidate.dismissed, opened = candidate.opened,
                                    supporting = candidate.supporting.map(AppIdentity::key).sorted(),
                                )
                                noticeLines += applicationContext.getString(
                                    if (reverted) R.string.rule_notice_default_reverted else R.string.rule_notice_default_applied,
                                    categoryLabel,
                                    applicationContext.getString(candidate.fromAction.label),
                                    applicationContext.getString(candidate.action.label),
                                    candidate.count,
                                )
                            }
                        } else {
                            app.change(next) { current -> current.copy(defaultProposals =
                                current.defaultProposals.filterNot { it.category == candidate.category } + candidate) }
                            defaultOutcome = DefaultOutcome(
                                candidate.category, candidate.fromAction, candidate.action,
                                applied = false, reverted = reverted, count = candidate.count,
                                dismissed = candidate.dismissed, opened = candidate.opened,
                                supporting = candidate.supporting.map(AppIdentity::key).sorted(),
                            )
                        }
                    }
                    summary = LearningSummary(
                        identity = proposal.identity,
                        category = proposal.category,
                        action = decision.action,
                        outcome = outcome,
                        count = evCount,
                        dismissed = evDismissed,
                        opened = evOpened,
                        previousAction = existing?.action ?: fallbackWithoutThis,
                        previousModel = existing?.model,
                        model = latestModel,
                        defaultOutcome = defaultOutcome,
                        channel = decision.channel,
                        channelName = decision.channelName,
                        contains = decision.contains,
                        aiCondition = decision.aiCondition,
                    )
                }
                // Persist only validated fields, which contain no copied prompt or model-generated prose.
                val persisted = nextRun.copy(proposal = summary?.toJson().orEmpty())
                finishRun(if (decision != null && !updated) persisted.copy(status = "UNCHANGED") else persisted)
            }
        }
        if (updated) app.ruleNotice(noticeLines)
    }

    private fun classificationCursorKey(identity: String, category: String) = "classify:$identity/$category"

    private fun selectClassificationTask(
        config: Configuration,
        recentCorrections: List<Snapshot>,
        allSnapshots: List<Snapshot>,
        processed: JSONObject,
    ): ClassificationTask? {
        return recentCorrections
            .groupBy { it.identity to it.correctedCategory!! }
            .entries
            .mapNotNull { (key, rows) ->
                val distinct = rows.distinctBy(Snapshot::life)
                if (distinct.size < 3) return@mapNotNull null
                val latestAt = distinct.maxOf { it.correctedAt ?: 0L }
                val seenAt = processed.optLong(classificationCursorKey(key.first, key.second))
                if (latestAt <= seenAt || "category:${key.second}" in config.paused) return@mapNotNull null
                val appRows = allSnapshots.filter {
                    it.identity == key.first && !it.protected && it.exceptionId == null &&
                        config.exception(it.app, it.searchableFields) == null
                }
                val candidates = extractDeterministicClassificationCandidates(key.first, key.second, distinct, appRows)
                val otherRows = appRows.filter { it.correctedCategory != key.second && it.life !in distinct.map(Snapshot::life).toSet() }
                    .sortedByDescending(Snapshot::capturedAt)
                    .take(8)
                ClassificationTask(key.first, key.second, latestAt, distinct, otherRows, candidates)
            }
            .minByOrNull { task -> task.correctedRows.minOf { it.correctedAt ?: Long.MAX_VALUE } }
    }

    internal suspend fun eligible(config: Configuration, model: String, now: Long): List<Sample> =
        dao.samples(now - 30 * DAY).filter {
            val app = AppIdentity.parse(it.identity)
            it.model == model && app in config.managed && config.exception(app, it.searchableFields) == null
        }.distinctBy(Sample::life)

    private fun prompt(batch: Batch): String {
        val root = JSONObject()
        if (batch.classificationTask != null) {
            val task = batch.classificationTask
            root.put("classificationTask", JSONObject()
                .put("identity", task.identity)
                .put("targetCategory", task.targetCategory)
                .put("count", task.correctedRows.size)
                .put("deterministicCandidates", JSONArray(task.deterministicCandidates.take(6).map { cand ->
                    JSONObject()
                        .put("channel", cand.channel)
                        .put("channelName", cand.channelName)
                        .put("contains", cand.contains)
                        .put("count", cand.matchingCorrections.size)
                }))
                .put("correctedExamples", JSONArray(task.correctedRows.take(8).map { row ->
                    JSONObject()
                        .put("channel", row.channel)
                        .put("channelName", row.channelName)
                        .put("originalCategory", row.category)
                        .put("title", row.title.take(100))
                        .put("body", row.body.take(220))
                }))
                .put("nonMatchingExamples", JSONArray(task.otherAppRows.map { row ->
                    JSONObject()
                        .put("channel", row.channel)
                        .put("channelName", row.channelName)
                        .put("category", row.displayCategory)
                        .put("title", row.title.take(100))
                        .put("body", row.body.take(220))
                })))
        }
        return root
            .put("groups", JSONArray(batch.groups.map { (group, samples) ->
                val subgroups = extractSubgroups(samples)
                val dismissedExamples = samples.filter { it.kind == "USER_DISMISSED" }.take(6)
                val openedExamples = samples.filter { it.kind == "CLICK_REMOVED" }.take(5)
                JSONObject().put("identity", group.first).put("category", group.second).put("count", samples.size)
                    .put("dismissed", samples.count { it.kind == "USER_DISMISSED" })
                    .put("opened", samples.count { it.kind == "CLICK_REMOVED" })
                    .put("examples", JSONArray(samples.sortedBy { it.kind != "CLICK_REMOVED" }.take(3).map {
                        JSONObject().put("channel", it.channel).put("channelName", it.channelName)
                            .put("title", it.title.take(100)).put("body", it.body.take(220)).put("event", it.kind)
                    }))
                    .put("openedExamples", JSONArray(openedExamples.map {
                        JSONObject().put("channel", it.channel).put("channelName", it.channelName)
                            .put("title", it.title.take(100)).put("body", it.body.take(180))
                    }))
                    .put("dismissedExamples", JSONArray(dismissedExamples.map {
                        JSONObject().put("channel", it.channel).put("channelName", it.channelName)
                            .put("title", it.title.take(100)).put("body", it.body.take(180))
                    }))
                    .put("subgroups", JSONArray(subgroups.map { sub ->
                        JSONObject()
                            .put("channel", sub.channel)
                            .put("channelName", sub.channelName)
                            .put("contains", sub.contains)
                            .put("count", sub.count)
                            .put("dismissed", sub.dismissed)
                            .put("opened", sub.opened)
                            .put("examples", JSONArray(sub.examples.map { ex ->
                                JSONObject().put("title", ex.title.take(100)).put("body", ex.body.take(160)).put("event", ex.kind)
                            }))
                    }))
            }))
            .put("categories", JSONArray(batch.config.categories.map {
                JSONObject().put("id", it.id).put("name", it.name).put("description", it.description).put("action", it.action.name)
            }))
            .put("classificationRules", JSONArray(batch.config.classificationRules.take(32).map {
                JSONObject().put("identity", it.app?.key).put("channel", it.channel).put("contains", it.contains)
                    .put("aiCondition", it.aiCondition).put("category", it.category)
                    .put("pinned", it.pinned).put("paused", it.id in batch.config.paused)
            }))
            .put("rules", JSONArray(batch.config.rules.take(32).map {
                JSONObject().put("identity", it.app?.key).put("category", it.category)
                    .put("channel", it.channel).put("contains", it.contains).put("aiCondition", it.aiCondition)
                    .put("action", it.action.name).put("pinned", it.pinned).put("paused", it.id in batch.config.paused)
            }))
            .put("feedback", JSONArray(batch.corrections.map {
                JSONObject().put("identity", it.identity).put("category", it.category).put("rule", it.rule)
                    .put("channel", it.channel).put("title", it.title.take(100))
            }))
            .put("classificationCorrections", JSONArray(batch.classificationCorrections.map {
                JSONObject().put("identity", it.identity).put("channel", it.channel).put("channelName", it.channelName)
                    .put("originalCategory", it.category).put("correctedCategory", it.correctedCategory)
                    .put("title", it.title.take(100)).put("body", it.body.take(220))
            })).toString()
    }

    private suspend fun validate(
        proposal: Proposal,
        config: Configuration,
        rows: List<Sample>,
        model: String,
        aiMatchedLives: Set<String>?,
    ): Rule? {
        if (proposal.kind != ProposalKind.ACTION) return null
        val identity = AppIdentity.parse(proposal.identity)
        val category = config.categories.firstOrNull { it.id == proposal.category } ?: return null
        val records = dao.snapshots()
        val counterexample = records.any { row ->
            row.matchesProposalScope(proposal, aiMatchedLives, requireProposalCategory = false) && (
                row.category == proposal.category && row.feedback ||
                    row.correctedCategory != null && !row.protected && row.exceptionId == null &&
                    config.exception(row.app, row.searchableFields) == null &&
                    (row.category == proposal.category || row.correctedCategory == proposal.category)
                )
        }
        if (!validEvidence(proposal, rows, counterexample, aiMatchedLives)) return null
        val targetScopeKey = scopeKey(identity.key, category.id, proposal.channel, proposal.contains, proposal.aiCondition)
        if ("category:${category.id}" in config.paused ||
            scopeKey(identity.key, category.id) in config.learningBlocked ||
            targetScopeKey in config.learningBlocked
        ) return null
        val existing = config.rules.firstOrNull { it.learned && it.scopeKey == targetScopeKey }
        if (existing?.pinned == true || existing?.id in config.paused) return null
        val conflicts = if (!proposal.hasSubScope) {
            config.rules.any {
                (!it.learned || it.pinned || it.id in config.paused) &&
                    (it.app == null || it.app == identity) && (it.category == null || it.category == category.id)
            }
        } else {
            config.rules.any {
                (!it.learned || it.pinned || it.id in config.paused) &&
                    (it.app == null || it.app == identity) &&
                    (it.category == null || it.category == category.id) &&
                    (it.isCategoryWide || it.scopeKey == targetScopeKey)
            }
        }
        if (conflicts) return null
        val evidence = rows.filter { it.matchesProposalScope(proposal, aiMatchedLives) }
        val resolvedChannelName = proposal.channel?.let { ch ->
            evidence.firstNotNullOfOrNull { it.channelName?.takeIf(String::isNotBlank) }
                ?: records.firstOrNull { it.identity == proposal.identity && it.channel == ch && !it.channelName.isNullOrBlank() }?.channelName
        }
        val rule = (existing ?: Rule(
            id = UUID.randomUUID().toString(),
            app = identity,
            category = category.id,
            action = proposal.action,
            learned = true,
            order = config.rules.size,
            contains = proposal.contains,
            channel = proposal.channel,
            channelName = resolvedChannelName,
            aiCondition = proposal.aiCondition,
        )).copy(
            action = proposal.action,
            contains = proposal.contains,
            channel = proposal.channel,
            channelName = resolvedChannelName,
            aiCondition = proposal.aiCondition,
            model = model,
            evidenceCount = evidence.size,
            dismissedCount = evidence.count { it.kind == "USER_DISMISSED" },
            openedCount = evidence.count { it.kind == "CLICK_REMOVED" },
            learnedAt = System.currentTimeMillis(),
        )
        val candidate = config.rules.filterNot { it.id == rule.id } + rule
        val clickedLives = rows.filter { it.identity == proposal.identity && it.kind == "CLICK_REMOVED" }
            .mapTo(mutableSetOf(), Sample::life)
        if (proposal.action == Action.REMOVE && records.any { row ->
                row.app == identity && row.category == category.id &&
                    (row.protected || row.exceptionId != null || config.exception(row.app, row.searchableFields) != null ||
                        row.feedback || row.life in clickedLives) &&
                    replay(row, category, config, candidate, model, aiMatchedLives) == Action.REMOVE
            }) return null
        return rule
    }

    private suspend fun validateClassification(
        proposal: Proposal,
        config: Configuration,
        model: String,
        aiMatchedLives: Set<String>?,
    ): ClassificationRule? {
        if (proposal.kind != ProposalKind.CLASSIFY || !proposal.hasSubScope) return null
        val identity = AppIdentity.parse(proposal.identity)
        if (identity !in config.managed) return null
        val targetCategory = config.categories.firstOrNull { it.id == proposal.category } ?: return null
        if ("category:${targetCategory.id}" in config.paused) return null
        val allRecords = dao.snapshots()
        val appSnapshots = allRecords.filter {
            it.identity == proposal.identity && !it.protected && it.exceptionId == null &&
                config.exception(it.app, it.searchableFields) == null
        }
        val positive = validClassificationEvidence(proposal, appSnapshots, aiMatchedLives, minCorrections = 3) ?: return null
        val resolvedChannelName = proposal.channel?.let { ch ->
            positive.firstNotNullOfOrNull { it.channelName?.takeIf(String::isNotBlank) }
                ?: appSnapshots.firstOrNull { it.channel == ch && !it.channelName.isNullOrBlank() }?.channelName
        }
        val candidateRule = ClassificationRule(
            id = UUID.randomUUID().toString(),
            app = identity,
            category = targetCategory.id,
            learned = true,
            order = config.classificationRules.size,
            channel = proposal.channel,
            channelName = resolvedChannelName,
            contains = proposal.contains,
            aiCondition = proposal.aiCondition,
            model = model.takeIf { proposal.aiCondition != null },
            evidenceCount = positive.size,
            learnedAt = System.currentTimeMillis(),
        )
        if (candidateRule.scopeKey in config.learningBlocked) return null
        val existing = config.classificationRules.firstOrNull { it.learned && it.scopeKey == candidateRule.scopeKey }
        if (existing?.pinned == true || existing?.id in config.paused) return null
        val conflicts = config.classificationRules.any {
            (!it.learned || it.pinned || it.id in config.paused) && it.scopeKey == candidateRule.scopeKey
        }
        if (conflicts) return null

        // Ensure reclassifying into targetCategory would not cause protected or feedback items to be removed.
        if (allRecords.any { row ->
                row.app == identity &&
                    (row.protected || row.exceptionId != null || config.exception(row.app, row.searchableFields) != null || row.feedback) &&
                    row.matchesProposalScope(proposal, aiMatchedLives, requireProposalCategory = false) &&
                    replay(row, targetCategory, config, config.rules, model, aiMatchedLives) == Action.REMOVE
            }) return null

        return existing?.copy(
            category = targetCategory.id,
            channel = proposal.channel,
            channelName = resolvedChannelName,
            contains = proposal.contains,
            aiCondition = proposal.aiCondition,
            model = model.takeIf { proposal.aiCondition != null },
            evidenceCount = positive.size,
            learnedAt = System.currentTimeMillis(),
        ) ?: candidateRule
    }

    private fun replay(
        row: Snapshot,
        category: Category,
        config: Configuration,
        rules: List<Rule>,
        model: String,
        aiMatchedLives: Set<String>?,
    ): Action {
        if (row.protected || row.exceptionId != null || config.exception(row.app, row.searchableFields) != null) {
            return Action.KEEP
        }
        val matchedAi = buildSet {
            rules.forEach { rule ->
                if (rule.aiCondition != null && aiMatchedLives != null && row.life in aiMatchedLives) {
                    add(normalized(rule.aiCondition))
                }
            }
        }
        return resolve(
            app = row.app,
            category = category.id,
            fallback = config.defaultAction(category, model),
            rules = rules,
            paused = config.paused,
            fields = row.searchableFields,
            model = model,
            channelId = row.channel,
            matchedAiConditions = matchedAi,
        ).action
    }
}

/** "Learn now": one learning pass without the idle and charging conditions. */
class ManualLearningWorker(context: Context, private val params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        LearningWorker(applicationContext, params).runNow()
        return Result.success()
    }
}

/** "Classify now": classifies the notifications that wait for the idle, charging time. */
class ManualClassificationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SoricheApp
        val before = app.dao.pending()
        return try {
            // The first request after the decision model was unloaded can run into its load time; the next one is warm.
            try { app.classifyDeferred { true } }
            catch (e: TimeoutCancellationException) {
                app.recordFailure(Failure.DEFERRED, "CLASSIFY", e)
                app.classifyDeferred { true }
            }
            val left = app.dao.pending()
            app.notice.value = applicationContext.getString(R.string.classify_now_done, before - left, before)
            Result.success()
        } catch (e: TimeoutCancellationException) {
            val kind = app.recordFailure(Failure.DEFERRED, "CLASSIFY", e)
            app.notice.value = applicationContext.getString(R.string.classify_now_failed, applicationContext.getString(kind.label))
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val kind = app.recordFailure(Failure.DEFERRED, "CLASSIFY", e)
            app.notice.value = applicationContext.getString(R.string.classify_now_failed, applicationContext.getString(kind.label))
            Result.success()
        }
    }
}

object ManualWork {
    const val LEARN = "manual-learn"
    const val CLASSIFY = "manual-classify"

    fun learn(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(
        LEARN, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ManualLearningWorker>().build())

    fun classify(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(
        CLASSIFY, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ManualClassificationWorker>().build())
}

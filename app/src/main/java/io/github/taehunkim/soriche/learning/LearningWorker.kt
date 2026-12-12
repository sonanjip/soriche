package io.github.taehunkim.soriche.learning

import android.content.Context
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.taehunkim.ondolsaem.sdk.IdlePreset
import io.github.taehunkim.soriche.DAY
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.SoricheApp
import io.github.taehunkim.soriche.archive.*
import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.settings.objects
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
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Result.retry() }
    }
}

class LearningWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app get() = applicationContext as SoricheApp
    private val dao get() = app.dao
    override suspend fun doWork(): Result = runWhenIdle { app.idle.isIdle(IdlePreset.NORMAL) }

    internal suspend fun runWhenIdle(idle: () -> Boolean): Result {
        if (!idle() || !app.configuration().learning) return Result.success()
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
        } catch (_: TimeoutCancellationException) {
            Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private data class Batch(
        val config: Configuration, val run: LearningRun, val groups: Map<Pair<String, String>, List<Sample>>,
        val corrections: List<Snapshot>,
        val classificationCorrections: List<Snapshot>,
    )

    private suspend fun learn(idle: () -> Boolean) {
        val now = System.currentTimeMillis()
        val decisionModel = withTimeout(15_000) { app.models.decisionModel() }
        val batch = app.gate.withLock {
            val config = app.invalidateModelDefaults(app.configuration(), decisionModel)
            val run = dao.run() ?: return
            if (!config.learning || !idle() || run.firstCapture == 0L || now - run.firstCapture < DAY) return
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
            selected ?: return
            val pending = run.copy(boundary = boundary, status = "RUNNING", proposal = "")
            dao.run(pending)
            val corrections = dao.snapshots().asSequence().filter { row ->
                row.feedback && row.app in config.managed && row.exceptionId == null && !row.protected &&
                    config.exception(row.app, row.fields) == null
            }.sortedByDescending(Snapshot::capturedAt).take(8).toList()
            val cutoff = now - minOf(30, config.retentionDays) * DAY
            val classificationCorrections = dao.recentClassificationCorrections(cutoff).asSequence().filter { row ->
                row.capturedAt >= cutoff && row.identity == selected.key.first && row.app in config.managed &&
                    config.exception(row.app, row.fields) == null && config.categories.any { it.id == row.correctedCategory }
            }.take(8).toList()
            Batch(config, pending, mapOf(selected.toPair()), corrections, classificationCorrections)
        }
        val (model, output) = app.models.propose(prompt(batch))
        val proposal = Proposal.parse(output)
        val latestModel = withTimeout(15_000) { app.models.decisionModel() }
        var updated = false
        app.gate.withLock {
            val config = app.configuration()
            if (!idle() || !config.learning || config.version != batch.config.version || latestModel != decisionModel ||
                dao.run() != batch.run) return
            if (batch.classificationCorrections.any { exemplar ->
                    val current = dao.snapshot(exemplar.life)
                    current?.correctedAt != exemplar.correctedAt || current?.correctedCategory != exemplar.correctedCategory
                }) return
            val shown = proposal?.let { batch.groups[it.identity to it.category] }
            val rows = eligible(config, latestModel, System.currentTimeMillis())
            val freshGroup = proposal?.let { p -> rows.filter { it.id <= batch.run.boundary &&
                it.identity == p.identity && it.category == p.category } }
            val sameEvidence = shown?.map(Sample::id) == freshGroup?.map(Sample::id)
            val decision = if (proposal != null && shown != null && sameEvidence) validate(proposal, config, rows, latestModel) else null
            val processed = JSONObject(batch.run.processed)
            val group = batch.groups.entries.single()
            processed.put(scopeKey(group.key.first, group.key.second), group.value.last().id)
            val retained = rows.map { scopeKey(it.identity, it.category) }.toSet()
            processed.keys().asSequence().toList().filterNot { it in retained }.forEach(processed::remove)
            val nextRun = batch.run.copy(boundary = 0, model = model, processed = processed.toString(),
                status = when {
                    proposal == null || shown == null -> "REJECTED"
                    decision == null -> "SUGGESTED"
                    else -> "APPLIED"
                },
                // Persist only validated fields, which contain no copied prompt or model-generated prose.
                proposal = proposal?.takeIf { shown != null }?.let { "${it.identity} / ${it.category} / ${it.action} / ${it.count}" }.orEmpty())
            app.db.withTransaction {
                if (!idle()) return@withTransaction
                if (decision != null) {
                    val existing = config.rules.firstOrNull { it.id == decision.id }
                    val category = config.categories.first { it.id == decision.category }
                    val matchesDefault = decision.action == config.defaultAction(category, latestModel)
                    val next = if (matchesDefault && existing == null) config
                    else if (!matchesDefault && existing != null && existing.action == decision.action && existing.model == decision.model) config
                    else app.change(config, applicationContext.getString(R.string.learned_reason),
                        proposal!!.count, unread = true) { current ->
                        current.copy(rules = current.rules.filterNot { it.id == decision.id } + if (matchesDefault) emptyList() else listOf(decision))
                    }
                    updated = next != config
                    val candidate = defaultCandidate(next, decision.category!!, decision.action, latestModel, rows, dao.snapshots())
                    if (candidate != null && next.defaultChanges.none { it.category == candidate.category && it.action == candidate.action && !it.invalidated && it.model == candidate.model && it.managed == candidate.managed && it.previousAction == candidate.previousAction }) {
                        if (next.autoApplyDefaults) {
                            val applied = app.change(next, applicationContext.getString(R.string.learned_reason), candidate.count, unread = true) {
                                it.copy(defaultChanges = it.defaultChanges.filterNot { old -> old.category == candidate.category } +
                                    if (candidate.action == candidate.previousAction) emptyList() else listOf(candidate),
                                    defaultProposals = it.defaultProposals.filterNot { old -> old.category == candidate.category })
                            }
                            updated = updated || applied != next
                        } else {
                            app.change(next) { current -> current.copy(defaultProposals =
                                current.defaultProposals.filterNot { it.category == candidate.category } + candidate) }
                        }
                    }
                }
                dao.run(if (decision != null && !updated) nextRun.copy(status = "UNCHANGED") else nextRun)
            }
        }
        if (updated) app.ruleNotice()
    }

    internal suspend fun eligible(config: Configuration, model: String, now: Long): List<Sample> =
        dao.samples(now - 30 * DAY).filter {
            val app = AppIdentity.parse(it.identity)
            val fields = listOf(it.title, it.body) + JSONArray(it.conversation).objects().map { msg -> msg.getString("text") }
            it.model == model && app in config.managed && config.exception(app, fields) == null
        }.distinctBy(Sample::life)

    private fun prompt(batch: Batch): String = JSONObject()
        .put("groups", JSONArray(batch.groups.map { (group, samples) ->
            JSONObject().put("identity", group.first).put("category", group.second).put("count", samples.size)
                .put("dismissed", samples.count { it.kind == "USER_DISMISSED" })
                .put("opened", samples.count { it.kind == "CLICK_REMOVED" })
                .put("examples", JSONArray(samples.sortedBy { it.kind != "CLICK_REMOVED" }.take(3).map {
                    JSONObject().put("title", it.title.take(100)).put("body", it.body.take(220)).put("event", it.kind)
                }))
        }))
        .put("categories", JSONArray(batch.config.categories.map {
            JSONObject().put("id", it.id).put("name", it.name).put("description", it.description).put("action", it.action.name)
        }))
        .put("rules", JSONArray(batch.config.rules.take(32).map {
            JSONObject().put("identity", it.app?.key).put("category", it.category).put("action", it.action.name)
                .put("pinned", it.pinned).put("paused", it.id in batch.config.paused)
        }))
        .put("feedback", JSONArray(batch.corrections.map {
            JSONObject().put("identity", it.identity).put("category", it.category).put("rule", it.rule)
                .put("title", it.title.take(100))
        }))
        .put("classificationCorrections", JSONArray(batch.classificationCorrections.map {
            JSONObject().put("identity", it.identity).put("channel", it.channel)
                .put("originalCategory", it.category).put("correctedCategory", it.correctedCategory)
                .put("title", it.title.take(100)).put("body", it.body.take(220))
        })).toString()

    private suspend fun validate(proposal: Proposal, config: Configuration, rows: List<Sample>, model: String): Rule? {
        val identity = AppIdentity.parse(proposal.identity)
        val category = config.categories.firstOrNull { it.id == proposal.category } ?: return null
        val records = dao.snapshots()
        val counterexample = records.any { row ->
            row.identity == proposal.identity && (
                row.category == proposal.category && row.feedback ||
                    row.correctedCategory != null && !row.protected && row.exceptionId == null &&
                    config.exception(row.app, row.fields) == null &&
                    (row.category == proposal.category || row.correctedCategory == proposal.category)
                )
        }
        if (!validEvidence(proposal, rows, counterexample)) return null
        if ("category:${category.id}" in config.paused || scopeKey(identity.key, category.id) in config.learningBlocked) return null
        val existing = config.rules.firstOrNull { it.learned && it.app == identity && it.category == category.id }
        if (existing?.pinned == true || existing?.id in config.paused) return null
        val conflicts = config.rules.any {
            (!it.learned || it.pinned || it.id in config.paused) &&
                (it.app == null || it.app == identity) && (it.category == null || it.category == category.id)
        }
        if (conflicts) return null
        val evidence = rows.filter { it.identity == proposal.identity && it.category == proposal.category }
        val rule = (existing ?: Rule(UUID.randomUUID().toString(), identity, category.id, proposal.action, true, config.rules.size))
            .copy(action = proposal.action, model = model, evidenceCount = evidence.size,
                dismissedCount = evidence.count { it.kind == "USER_DISMISSED" },
                openedCount = evidence.count { it.kind == "CLICK_REMOVED" }, learnedAt = System.currentTimeMillis())
        val candidate = config.rules.filterNot { it.id == rule.id } + rule
        if (proposal.action == Action.REMOVE && records.any { row ->
                row.app == identity && row.category == category.id &&
                    (row.protected || row.exceptionId != null || config.exception(row.app, row.fields) != null || row.feedback) &&
                    replay(row, category, config, candidate, model) == Action.REMOVE
            }) return null
        return rule
    }

    private fun replay(row: Snapshot, category: Category, config: Configuration, rules: List<Rule>, model: String): Action =
        if (row.protected || row.exceptionId != null || config.exception(row.app, row.fields) != null) Action.KEEP
        else resolve(row.app, category.id, category.action, rules, config.paused, row.fields, model).action
}

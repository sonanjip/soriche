package io.github.taehunkim.soriche.capture

import android.app.Notification
import android.app.PendingIntent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.github.taehunkim.soriche.SoricheApp
import io.github.taehunkim.soriche.archive.Snapshot
import java.util.UUID

internal data class Stamp(val life: String, val revision: Long, val observed: Boolean, val policyEpoch: Long)

internal sealed interface CaptureEvent {
    data class Post(
        val notification: StatusBarNotification, val stamp: Stamp, val at: Long, val driver: CaptureDriver,
        val captureEpoch: Long, val receivedVersion: Long, val channelName: String? = null,
    ) : CaptureEvent
    data class Remove(val stamp: Stamp, val at: Long, val reason: Int, val requested: Boolean, val key: String? = null) : CaptureEvent
}

internal interface CaptureDriver {
    fun epoch(): Long
    fun current(event: CaptureEvent.Post): Boolean
    fun execute(event: CaptureEvent.Post, snapshot: Snapshot, remove: Boolean, post: () -> Boolean): Boolean
}

class SoricheListener : NotificationListenerService() {
    private val driver = object : CaptureDriver {
        override fun epoch() = synchronized(state) { generation }
        override fun current(event: CaptureEvent.Post) = synchronized(state) {
            connection && generation == event.stamp.policyEpoch && live[event.notification.key] == event.stamp
        }

        override fun execute(event: CaptureEvent.Post, snapshot: Snapshot, remove: Boolean, post: () -> Boolean): Boolean =
            executeCurrent(event, snapshot, remove, post)
    }
    private val app get() = application as SoricheApp
    private val state = Any()
    private val live = mutableMapOf<String, Stamp>()
    private val requested = mutableMapOf<String, Stamp>()
    private val remindersSent = mutableSetOf<String>()
    private var connection = false
    private var generation = 0L

    override fun onListenerConnected() {
        synchronized(state) {
            reset()
            connection = true
        }
        app.connected.value = true
        // Reconnection baselines are for archive display only. The callback never invents a removal.
        val ranking = runCatching { currentRanking }.getOrNull()
        runCatching { activeNotifications }.getOrNull().orEmpty().forEach { publish(it, false, ranking) }
    }

    override fun onListenerDisconnected() {
        synchronized(state) { reset() }
        app.connected.value = false
        app.actions.clear()
    }

    override fun onDestroy() {
        onListenerDisconnected()
        super.onDestroy()
    }

    private fun reset() {
        connection = false
        live.clear()
        requested.clear()
        remindersSent.clear()
        generation++
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = publish(sbn, true, runCatching { currentRanking }.getOrNull())

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap?) = publish(sbn, true, rankingMap)

    private fun channelLabel(sbn: StatusBarNotification, rankingMap: RankingMap?): String? = runCatching {
        val map = rankingMap ?: currentRanking ?: return null
        val out = Ranking()
        if (map.getRanking(sbn.key, out)) out.channel?.name?.toString()?.trim()?.takeIf(String::isNotEmpty) else null
    }.getOrNull()

    private fun publish(sbn: StatusBarNotification, observed: Boolean, rankingMap: RankingMap? = null) {
        if (sbn.packageName == packageName) return
        val channelName = channelLabel(sbn, rankingMap)
        synchronized(state) {
            if (!connection) return
            // Group summaries (an app's own, or the one Android adds when it bundles an app's notifications) only
            // repeat their children: never archived or processed.
            if (sbn.isSummary() && sbn.key !in live) return
            val previous = live[sbn.key]
            val stamp = Stamp(previous?.life ?: UUID.randomUUID().toString(), (previous?.revision ?: 0) + 1,
                previous?.observed ?: observed, generation)
            live[sbn.key] = stamp
            if (!app.mayCollect(sbn.packageName)) return
            if (!app.submit(CaptureEvent.Post(sbn, stamp, System.currentTimeMillis(), driver, app.captureEpoch, app.policyVersion, channelName))) {
                // Invalidate queued authority across the observation gap.
                generation++
                live.replaceAll { _, value -> value.copy(observed = false, policyEpoch = generation) }
                requested.clear()
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
        synchronized(state) {
            if (sbn.isSummary() && sbn.key !in live) return
            val stamp = live.remove(sbn.key) ?: if (reason == 23 && app.mayCollect(sbn.packageName))
                Stamp("", 0, false, generation) else return
            val ours = requested.remove(sbn.key) == stamp
            remindersSent.remove(sbn.key)
            app.submit(CaptureEvent.Remove(stamp, System.currentTimeMillis(), reason, ours, sbn.key))
        }
    }

    private fun executeCurrent(event: CaptureEvent.Post, snapshot: Snapshot, remove: Boolean, post: () -> Boolean): Boolean =
        synchronized(state) {
            if (!driver.current(event)) return@synchronized false
            runCatching {
                val active = getActiveNotifications(arrayOf(snapshot.key)).singleOrNull() ?: return@synchronized false
                val content = readContent(this, active)
                if (active.postTime != snapshot.postedAt || active.notification.channelId != snapshot.channel ||
                    active.groupKey != snapshot.groupKey || content.protected || content.fields != snapshot.fields)
                    return@synchronized false
                if (remove) {
                    cancelNotification(snapshot.key)
                    requested[snapshot.key] = event.stamp
                } else {
                    if (snapshot.key in remindersSent || !post()) return@synchronized false
                    remindersSent.add(snapshot.key)
                }
                true
            }.getOrDefault(false)
        }
}

internal class RuntimeActions {
    private data class Entry(val revision: Long, val actions: List<PendingIntent?>)
    private val refs = object : LinkedHashMap<String, Entry>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) = size > 128
    }
    @Synchronized fun put(life: String, revision: Long, open: PendingIntent?, actions: Array<Notification.Action>?) {
        refs[life] = Entry(revision, listOf(open) + actions.orEmpty().map { action ->
            action.actionIntent.takeIf { action.remoteInputs.isNullOrEmpty() }
        })
    }
    @Synchronized fun get(life: String, revision: Long, index: Int) =
        refs[life]?.takeIf { it.revision == revision }?.actions?.getOrNull(index)
    @Synchronized fun forget(life: String) { refs.remove(life) }
    @Synchronized fun clear() { refs.clear() }
}

private fun StatusBarNotification.isSummary() = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

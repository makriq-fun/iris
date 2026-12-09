package com.makriq.iris.notifications

import android.app.job.JobParameters
import android.app.job.JobService
import com.makriq.iris.IrisApplication
import com.makriq.iris.data.AccountState
import com.makriq.iris.protocol.ams.ServiceCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Battery-friendly periodic background event check (every 15 min via Android JobScheduler).
 * Used when the user prefers eco mode (no persistent status bar icon) or in Direct iCSee mode.
 */
class EventPollJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        pollJob?.cancel()
        pollJob = scope.launch {
            try {
                pollOnce()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        pollJob?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun pollOnce() {
        val container = (application as IrisApplication).container
        if (!container.settings.notificationsEnabled.value) return
        if (container.account.state.value is AccountState.Restoring) {
            container.account.restore()
        }

        val since = container.settings.lastNotifiedEventEpochMs()
            .takeIf { it > 0L }
            ?: (System.currentTimeMillis() - 15L * 60_000L).also {
                container.settings.setLastNotifiedEventEpochMs(it)
            }

        when (val st = container.account.state.value) {
            is AccountState.NodeSignedIn -> {
                val node = container.account.currentNodeClient ?: return
                val events = runCatching { node.fetchRecentEvents(sinceEpochMs = since, limit = 20) }
                    .getOrDefault(emptyList())
                for (ev in events) {
                    EventNotificationManager.notifyNodeEvent(this, container, ev)
                }
            }

            is AccountState.SignedIn -> {
                val now = LocalDateTime.now()
                val from = now.minusMinutes(25)
                val zone = ZoneId.systemDefault()
                for (dev in st.devices) {
                    val fresh = container.account.ensureFreshDevice(dev.serial) ?: dev
                    val pms = fresh.code(ServiceCode.PMS) ?: continue
                    val events = runCatching {
                        container.alarm.query(
                            serial = fresh.serial,
                            pmsCode = pms,
                            ownerId = fresh.ownerId,
                            from = from,
                            to = now.plusMinutes(1),
                            pageSize = 20,
                        )
                    }.getOrDefault(emptyList())

                    for (ev in events.sortedBy { it.timeText }) {
                        val epochMs = ev.time?.atZone(zone)?.toInstant()?.toEpochMilli() ?: continue
                        if (epochMs <= since) continue
                        EventNotificationManager.notifyDirectEvent(
                            context = this,
                            container = container,
                            eventId = "${fresh.serial}_${ev.id}",
                            serial = fresh.serial,
                            cameraName = fresh.name,
                            kind = ev.kind,
                            timeText = ev.timeText,
                            epochMs = epochMs,
                            imageUrl = ev.imageUrl,
                        )
                    }
                }
            }

            else -> Unit
        }
    }
}

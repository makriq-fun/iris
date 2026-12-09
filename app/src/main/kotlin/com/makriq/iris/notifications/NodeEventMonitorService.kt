package com.makriq.iris.notifications

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.makriq.iris.IrisApplication
import com.makriq.iris.MainActivity
import com.makriq.iris.R
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.NodeHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.WebSocket

/**
 * Lightweight foreground service maintaining a silent WebSocket to `WS /api/v1/events/stream`
 * on Iris Node so motion/person alerts arrive on the phone within seconds without FCM/Google.
 */
class NodeEventMonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null

    @Volatile
    private var activeWs: WebSocket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        EventNotificationManager.ensureChannels(this)
        startForegroundStatusNotification()

        if (monitorJob?.isActive != true) {
            monitorJob = scope.launch { runMonitorLoop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { activeWs?.cancel() }
        activeWs = null
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundStatusNotification() {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, EventNotificationManager.CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Iris")
            .setContentText("Ожидание уведомлений от сервера")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openApp)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                EventNotificationManager.MONITOR_NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(EventNotificationManager.MONITOR_NOTIFICATION_ID, notif)
        }
    }

    private suspend fun runMonitorLoop() {
        val container = (application as IrisApplication).container
        if (container.account.state.value is AccountState.Restoring) {
            container.account.restore()
        }

        var backoffMs = 3_000L
        while (scope.isActive) {
            if (!container.settings.notificationsEnabled.value || !container.settings.notificationsInstant.value) {
                stopSelf()
                return
            }
            val node = container.account.currentNodeClient
            if (node == null) {
                stopSelf()
                return
            }

            // Catch up any events that happened while offline/reconnecting.
            val since = container.settings.lastNotifiedEventEpochMs()
                .takeIf { it > 0L }
                ?: (System.currentTimeMillis() - 60_000L).also {
                    container.settings.setLastNotifiedEventEpochMs(it)
                }

            val catchUpErr = runCatching {
                val recent = node.fetchRecentEvents(sinceEpochMs = since, limit = 20)
                for (ev in recent) {
                    EventNotificationManager.notifyNodeEvent(this, container, ev)
                }
            }.exceptionOrNull()

            if (catchUpErr is NodeHttpException && (catchUpErr.statusCode == 401 || catchUpErr.statusCode == 403)) {
                stopSelf()
                return
            }

            val disconnected = CompletableDeferred<Throwable?>()
            val ws = node.openEventsWebSocket(
                onEvent = { dto ->
                    backoffMs = 3_000L
                    scope.launch {
                        EventNotificationManager.notifyNodeEvent(this@NodeEventMonitorService, container, dto)
                    }
                },
                onFailure = { err -> disconnected.complete(err) },
            )
            activeWs = ws

            val err = try {
                disconnected.await()
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                runCatching { ws.cancel() }
                if (activeWs === ws) activeWs = null
            }

            if (err is NodeHttpException && (err.statusCode == 401 || err.statusCode == 403)) {
                stopSelf()
                return
            }

            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
        }
    }
}

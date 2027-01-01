package com.makriq.iris.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.makriq.iris.MainActivity
import com.makriq.iris.R
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.AppContainer
import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.node.NodeEventDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Collections

object EventNotificationManager {

    const val CHANNEL_EVENTS = "iris_events"
    const val CHANNEL_MONITOR = "iris_monitor"
    const val MONITOR_NOTIFICATION_ID = 4100
    const val POLL_JOB_ID = 4101

    const val EXTRA_SERIAL = "iris_extra_serial"
    const val EXTRA_RECORDING_ID = "iris_extra_recording_id"
    const val EXTRA_EVENT_TIME = "iris_event_time"
    const val EXTRA_SEEK_MS = "iris_extra_seek_ms"

    private val seenEventIds: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val eventsChannel = NotificationChannel(
            CHANNEL_EVENTS,
            "События камер",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Уведомления о движении, людях и других событиях с камер"
        }
        val monitorChannel = NotificationChannel(
            CHANNEL_MONITOR,
            "Фоновый мониторинг",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "Тихий статус для мгновенных уведомлений от сервера Iris Node"
            setShowBadge(false)
        }
        manager.createNotificationChannel(eventsChannel)
        manager.createNotificationChannel(monitorChannel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Synchronizes foreground monitor service and periodic JobScheduler with current
     * user settings and active account mode (Iris Node vs Direct iCSee vs SignedOut).
     */
    fun syncBackgroundMonitoring(context: Context, container: AppContainer) {
        val appCtx = context.applicationContext
        ensureChannels(appCtx)

        val enabled = container.settings.notificationsEnabled.value
        val instant = container.settings.notificationsInstant.value
        val state = container.account.state.value
        val isNode = state is AccountState.NodeSignedIn
        val isSignedIn = state is AccountState.NodeSignedIn || state is AccountState.SignedIn

        if (!enabled || !isSignedIn || !hasNotificationPermission(appCtx)) {
            stopInstantService(appCtx)
            cancelPeriodicPoll(appCtx)
            return
        }

        if (isNode && instant) {
            cancelPeriodicPoll(appCtx)
            startInstantService(appCtx)
        } else {
            stopInstantService(appCtx)
            schedulePeriodicPoll(appCtx)
        }
    }

    fun startInstantService(context: Context) {
        val intent = Intent(context, NodeEventMonitorService::class.java)
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }
    }

    fun stopInstantService(context: Context) {
        runCatching {
            context.stopService(Intent(context, NodeEventMonitorService::class.java))
        }
    }

    private fun schedulePeriodicPoll(context: Context) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val existing = scheduler.getPendingJob(POLL_JOB_ID)
        if (existing != null) return
        val job = JobInfo.Builder(
            POLL_JOB_ID,
            ComponentName(context, EventPollJobService::class.java),
        )
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15L * 60_000L)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(job) }
    }

    private fun cancelPeriodicPoll(context: Context) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        runCatching { scheduler.cancel(POLL_JOB_ID) }
    }

    suspend fun notifyNodeEvent(
        context: Context,
        container: AppContainer,
        dto: NodeEventDto,
    ) {
        val kind = runCatching { EventKind.valueOf(dto.kind.uppercase()) }
            .getOrElse { AlarmClient.classify(dto.rawEvent) }
        val node = container.account.currentNodeClient
        val imageUrl = if (dto.hasImage && dto.imagePath.isNotBlank() && node != null) {
            node.eventImageUrl(dto.imagePath)
        } else {
            ""
        }
        val camName = dto.cameraName.ifBlank {
            container.account.camera(dto.serial)?.name ?: dto.serial
        }
        notifyInternal(
            context = context,
            container = container,
            eventId = dto.id,
            serial = dto.serial,
            cameraName = camName,
            kind = kind,
            timeText = dto.timeText,
            epochMs = dto.epochMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
            imageUrl = imageUrl,
            recordingId = dto.recordingId,
            recordingOffsetSeconds = dto.recordingOffsetSeconds,
        )
    }

    suspend fun notifyDirectEvent(
        context: Context,
        container: AppContainer,
        eventId: String,
        serial: String,
        cameraName: String,
        kind: EventKind,
        timeText: String,
        epochMs: Long,
        imageUrl: String,
    ) {
        notifyInternal(
            context = context,
            container = container,
            eventId = eventId,
            serial = serial,
            cameraName = cameraName,
            kind = kind,
            timeText = timeText,
            epochMs = epochMs,
            imageUrl = imageUrl,
            recordingId = null,
            recordingOffsetSeconds = 0,
        )
    }

    private suspend fun notifyInternal(
        context: Context,
        container: AppContainer,
        eventId: String,
        serial: String,
        cameraName: String,
        kind: EventKind,
        timeText: String,
        epochMs: Long,
        imageUrl: String,
        recordingId: String?,
        recordingOffsetSeconds: Int,
    ) {
        if (!container.settings.notificationsEnabled.value) return
        if (!hasNotificationPermission(context)) return
        val allowedKinds = container.settings.notificationKinds.value
        if (allowedKinds.isNotEmpty() && kind !in allowedKinds) return
        if (!markSeen(eventId)) return

        container.settings.setLastNotifiedEventEpochMs(epochMs)
        ensureChannels(context)

        val bitmap = if (imageUrl.isNotBlank()) {
            downloadThumbnailBitmap(container, imageUrl)
        } else {
            null
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_SERIAL, serial)
            putExtra(EXTRA_EVENT_TIME, epochMs)
            if (!recordingId.isNullOrBlank()) {
                putExtra(EXTRA_RECORDING_ID, recordingId)
                putExtra(EXTRA_SEEK_MS, recordingOffsetSeconds.coerceAtLeast(0) * 1_000L)
            }
        }
        val requestCode = (eventId.hashCode() and 0x7FFF_FFFF)
        val pending = PendingIntent.getActivity(
            context,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val clock = timeText.substringAfter(' ', timeText).take(8)
        val title = "$cameraName · ${kindLabel(kind)}"
        val subtitle = if (clock.isNotBlank()) "Обнаружено в $clock" else "Новое событие"

        val builder = NotificationCompat.Builder(context, CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setWhen(epochMs)
            .setContentIntent(pending)

        if (bitmap != null) {
            builder
                .setLargeIcon(bitmap)
                .setStyle(
                    NotificationCompat.BigPictureStyle()
                        .bigPicture(bitmap)
                        .bigLargeIcon(null as Bitmap?),
                )
        }

        try {
            NotificationManagerCompat.from(context).notify(requestCode, builder.build())
        } catch (_: SecurityException) {
            // Permission revoked concurrently
        }
    }

    private fun markSeen(eventId: String): Boolean = synchronized(seenEventIds) {
        if (eventId in seenEventIds) return false
        seenEventIds.add(eventId)
        if (seenEventIds.size > 400) {
            val iter = seenEventIds.iterator()
            repeat(100) {
                if (iter.hasNext()) {
                    iter.next()
                    iter.remove()
                }
            }
        }
        true
    }

    private suspend fun downloadThumbnailBitmap(container: AppContainer, url: String): Bitmap? =
        withContext(Dispatchers.IO) {
            val bytes = container.account.currentNodeClient?.downloadImageBytes(url)
                ?: runCatching {
                    val req = Request.Builder().url(url).get().build()
                    container.http.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) resp.body?.bytes() else null
                    }
                }.getOrNull()
            if (bytes == null || bytes.isEmpty()) return@withContext null
            runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                var sample = 1
                while (opts.outWidth / sample > 960 || opts.outHeight / sample > 960) {
                    sample *= 2
                }
                BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )
            }.getOrNull()
        }

    fun kindLabel(kind: EventKind): String = when (kind) {
        EventKind.HUMAN -> "Человек"
        EventKind.MOTION -> "Движение"
        EventKind.VEHICLE -> "Автомобиль"
        EventKind.DOORBELL -> "Звонок"
        EventKind.PET -> "Животное"
        EventKind.LINE_CROSS -> "Пересечение линии"
        EventKind.AREA_INTRUSION -> "Проникновение"
        EventKind.FACE -> "Лицо"
        EventKind.OTHER -> "Событие"
    }
}

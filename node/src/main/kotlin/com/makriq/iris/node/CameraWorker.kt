package com.makriq.iris.node

import com.makriq.iris.protocol.CameraConnection
import com.makriq.iris.protocol.StreamEndReason
import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.alarm.AlarmEvent
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.ams.ServiceCode
import com.makriq.iris.protocol.media.HevcNal
import com.makriq.iris.protocol.node.NodeCameraDto
import com.makriq.iris.protocol.node.NodeLiveFrame
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.StreamQuality
import com.makriq.iris.protocol.status.AgentClient
import com.makriq.iris.protocol.status.StatusClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiveSubscriber(
    val tokenName: String,
) {
    val frames = Channel<ByteArray>(capacity = 128, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    fun offer(frame: ByteArray) {
        frames.trySend(frame)
    }
    fun close() {
        frames.close()
    }
}

/**
 * Manages a single camera's lifecycle on Iris Node:
 * - Recording in `CONTINUOUS`, `MOTION` (Option A RAM pre-buffer or Option B connect-on-alarm),
 *   `SD_SYNC`, or `OFF` mode.
 * - Zero-transcode live WebSocket fan-out (with instant GOP replay or on-demand wake).
 * - PMS alarm polling + local snapshot archival.
 * - Periodic preview JPEG extraction and PTZ forwarding.
 */
class CameraWorker(
    @Volatile var device: CameraDevice,
    private val config: NodeConfig,
    private val db: NodeDatabase,
    private val muxer: Mp4Muxer,
    private val statusClient: StatusClient,
    private val agentClient: AgentClient,
    private val alarmClient: AlarmClient,
    private val httpClient: OkHttpClient,
    private val clientToken: String,
    private val ensureFreshDevice: suspend (serial: String, force: Boolean) -> CameraDevice?,
) {
    private val log = LoggerFactory.getLogger("CameraWorker[${device.serial.takeLast(6)}]")
    private val dataDir = File(config.storage.dir)
    private val mode: RecordingMode = config.recording.effectiveMode(device.serial)
    private val quality: StreamQuality = config.recording.effectiveQuality(device.serial)
    private val keepStreamAlive: Boolean = config.recording.effectiveKeepStreamAlive(device.serial)

    private val ringBuffer = GopRingBuffer(
        maxDurationMs = (config.recording.motion.preBufferSeconds.coerceIn(3, 60) * 1000L),
    )
    private val subscribers = CopyOnWriteArrayList<LiveSubscriber>()

    private val online = AtomicBoolean(false)
    private val recordingActive = AtomicBoolean(false)
    private val lastFrameEpochMs = AtomicLong(0L)
    private val lastPreviewEpochMs = AtomicLong(0L)

    // Motion recording state (guarded by clipLock)
    private val clipLock = Any()
    private var activeClip: Mp4Muxer.ClipWriter? = null
    private var activeClipTrigger: String = "continuous"
    private var motionDeadlineMs: Long = 0L
    private var currentConfigBlob: ByteArray? = null

    @Volatile
    private var activeStreamQuality: StreamQuality =
        if (mode == RecordingMode.SD_CONTINUOUS_HD_MOTION) StreamQuality.SD else quality

    private val qualitySwitchRequested = AtomicBoolean(false)

    @Volatile
    private var activeConnection: CameraConnection? = null

    // Signal channel used to wake Option B (connect-on-alarm / on-demand live) immediately.
    private val wakeSignal = Channel<Unit>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private var streamJob: Job? = null
    private var alarmJob: Job? = null
    private var sdSyncJob: Job? = null
    private var parentScope: CoroutineScope? = null

    fun previewFile(): File = File(dataDir, "previews/${sanitize(device.serial)}.jpg")

    fun start(scope: CoroutineScope) {
        parentScope = scope
        log.info(
            "Starting worker for '{}' ({}) mode={} quality={} keepStreamAlive={}",
            device.name,
            device.serial,
            mode,
            quality,
            keepStreamAlive,
        )
        streamJob = scope.launch(Dispatchers.IO) { runStreamSupervisor() }
        if (config.recording.syncEvents ||
            mode == RecordingMode.MOTION ||
            mode == RecordingMode.SD_CONTINUOUS_HD_MOTION
        ) {
            alarmJob = scope.launch(Dispatchers.IO) { runAlarmPoller() }
        }
        if (mode == RecordingMode.SD_SYNC) {
            sdSyncJob = scope.launch(Dispatchers.IO) { runSdSyncLoop() }
        }
    }

    fun stop() {
        streamJob?.cancel()
        alarmJob?.cancel()
        sdSyncJob?.cancel()
        runCatching { activeConnection?.close() }
        subscribers.forEach { it.close() }
        subscribers.clear()
        synchronized(clipLock) {
            finalizeActiveClipLocked()
        }
    }

    fun statusDto(): NodeCameraDto {
        val preview = previewFile()
        return NodeCameraDto(
            serial = device.serial,
            name = device.name,
            shared = device.shared,
            online = online.get(),
            recordingMode = mode.name.lowercase(),
            recordingActive = recordingActive.get(),
            quality = activeStreamQuality.name,
            hasPreview = preview.exists() && preview.length() > 0L,
            lastFrameEpochMs = lastFrameEpochMs.get(),
        )
    }

    fun subscribeLive(tokenName: String): LiveSubscriber {
        val sub = LiveSubscriber(tokenName)
        // Replay latest GOP immediately if stream is already warm.
        for (chunk in ringBuffer.snapshotLatestGop()) {
            when (chunk) {
                is GopRingBuffer.MediaChunk.Video -> sub.offer(NodeLiveFrame.encode(NodeLiveFrame.TYPE_VIDEO, chunk.bytes))
                is GopRingBuffer.MediaChunk.Audio -> sub.offer(NodeLiveFrame.encode(NodeLiveFrame.TYPE_AUDIO, chunk.bytes))
            }
        }
        subscribers += sub
        wakeSignal.trySend(Unit)
        return sub
    }

    fun unsubscribeLive(subscriber: LiveSubscriber) {
        subscribers.remove(subscriber)
        subscriber.close()
    }

    fun disconnectTokenSubscribers(tokenName: String) {
        val doomed = subscribers.filter { it.tokenName == tokenName }
        for (sub in doomed) {
            subscribers.remove(sub)
            sub.close()
        }
    }

    fun sendPtz(direction: PtzDirection, step: Int, start: Boolean): Boolean {
        val conn = activeConnection ?: return false
        return runCatching {
            conn.ptz(direction, step, start)
            true
        }.getOrDefault(false)
    }

    /** Called by AlarmPoller when a matching motion/AI event is observed. */
    internal fun onMotionTrigger(kind: EventKind, nowMs: Long = System.currentTimeMillis()) {
        if (mode != RecordingMode.MOTION && mode != RecordingMode.SD_CONTINUOUS_HD_MOTION) return
        val postMs = config.recording.motion.postBufferSeconds.coerceIn(5, 300) * 1000L
        var interruptForHdSwitch = false
        synchronized(clipLock) {
            motionDeadlineMs = maxOf(motionDeadlineMs, nowMs + postMs)
            when (mode) {
                RecordingMode.SD_CONTINUOUS_HD_MOTION -> {
                    activeClipTrigger = kind.name.lowercase()
                    if (activeStreamQuality != StreamQuality.HD) {
                        interruptForHdSwitch = true
                    }
                }

                RecordingMode.MOTION -> {
                    if (activeClip == null && keepStreamAlive) {
                        // Option A: flush RAM pre-buffer into a fresh clip right away!
                        val preFrames = ringBuffer.snapshotPreBuffer()
                        if (preFrames.isNotEmpty()) {
                            val firstTs = preFrames.first().timestampMs
                            val writer = muxer.ClipWriter(startEpochMs = firstTs)
                            for (chunk in preFrames) {
                                when (chunk) {
                                    is GopRingBuffer.MediaChunk.Video -> writer.writeVideo(chunk.bytes, chunk.timestampMs)
                                    is GopRingBuffer.MediaChunk.Audio -> writer.writeAudio(chunk.bytes)
                                }
                            }
                            activeClip = writer
                            activeClipTrigger = kind.name.lowercase()
                            recordingActive.set(true)
                            log.info(
                                "Motion clip started (Option A pre-buffer={} frames, kind={})",
                                writer.frameCount,
                                kind,
                            )
                        }
                    } else if (activeClip == null && !keepStreamAlive) {
                        activeClipTrigger = kind.name.lowercase()
                    }
                }

                RecordingMode.CONTINUOUS, RecordingMode.SD_SYNC, RecordingMode.OFF -> Unit
            }
        }
        if (interruptForHdSwitch) {
            log.info("Motion detected ({}) — switching stream from SD to HD", kind)
            qualitySwitchRequested.set(true)
            runCatching { activeConnection?.close() }
        }
        if (mode == RecordingMode.MOTION && !keepStreamAlive) {
            wakeSignal.trySend(Unit)
        }
    }

    internal fun desiredStreamQuality(nowMs: Long = System.currentTimeMillis()): StreamQuality {
        if (mode != RecordingMode.SD_CONTINUOUS_HD_MOTION) return quality
        val inMotion = synchronized(clipLock) { nowMs < motionDeadlineMs }
        return if (inMotion) StreamQuality.HD else StreamQuality.SD
    }

    private fun needsLiveStreamNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (subscribers.isNotEmpty()) return true
        return when (mode) {
            RecordingMode.CONTINUOUS, RecordingMode.SD_CONTINUOUS_HD_MOTION -> true
            RecordingMode.MOTION -> keepStreamAlive || synchronized(clipLock) { nowMs < motionDeadlineMs }
            RecordingMode.SD_SYNC, RecordingMode.OFF -> false
        }
    }

    private suspend fun runStreamSupervisor() {
        var backoffMs = 2_000L
        var forceRefresh = false
        while (parentScope?.isActive != false) {
            if (!needsLiveStreamNow()) {
                online.set(false)
                recordingActive.set(false)
                // Sleep until either a motion trigger or a Live viewer wakes us, checking periodically.
                val woke = kotlinx.coroutines.withTimeoutOrNull(3_000L) { wakeSignal.receive() }
                if (woke == null) continue
                continue
            }

            val fresh = ensureFreshDevice(device.serial, forceRefresh)
            if (fresh != null) {
                device = fresh
            }
            if (device.code(ServiceCode.RPS).isNullOrBlank()) {
                log.warn("Camera {} has no RPS auth code; retrying later", device.serial)
                delay(30_000L)
                forceRefresh = true
                continue
            }

            val sessionQuality = desiredStreamQuality()
            activeStreamQuality = sessionQuality
            qualitySwitchRequested.set(false)

            val conn = CameraConnection(
                device = device,
                status = statusClient,
                agent = agentClient,
                clientToken = clientToken,
            )
            activeConnection = conn

            // Monitor idle shutdown (Option B) and SD<->HD transitions while streaming.
            val idleGuard = parentScope?.launch(Dispatchers.IO) {
                while (isActive) {
                    delay(500L)
                    val now = System.currentTimeMillis()
                    synchronized(clipLock) {
                        if (mode == RecordingMode.MOTION && activeClip != null && now >= motionDeadlineMs) {
                            finalizeActiveClipLocked()
                        }
                    }
                    if (mode == RecordingMode.SD_CONTINUOUS_HD_MOTION) {
                        val wanted = desiredStreamQuality(now)
                        if (wanted != sessionQuality) {
                            log.info("Transitioning stream quality {} -> {}", sessionQuality, wanted)
                            qualitySwitchRequested.set(true)
                            conn.close()
                            break
                        }
                    }
                    if (!needsLiveStreamNow(now)) {
                        log.info("No active motion or live viewers; closing on-demand stream")
                        conn.close()
                        break
                    }
                }
            }

            val startedAt = System.currentTimeMillis()
            val endReason = try {
                conn.runLive(
                    quality = sessionQuality,
                    onVideoUnit = { unit -> handleVideoUnit(unit) },
                    onAudioFrame = { alaw -> handleAudioFrame(alaw) },
                    onFirstFrame = {
                        online.set(true)
                        backoffMs = 2_000L
                        forceRefresh = false
                        log.info("Live stream connected ({})", sessionQuality)
                    },
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                if (!qualitySwitchRequested.get()) {
                    log.warn("Live stream error: {}", err.message)
                    forceRefresh = true
                }
                StreamEndReason.DISCONNECTED
            } finally {
                idleGuard?.cancel()
                conn.close()
                if (activeConnection === conn) activeConnection = null
                online.set(false)
                synchronized(clipLock) {
                    finalizeActiveClipLocked()
                }
            }

            if (qualitySwitchRequested.getAndSet(false)) {
                ringBuffer.clear()
                backoffMs = 2_000L
                continue
            }

            if (endReason == StreamEndReason.CANCELLED && !needsLiveStreamNow()) {
                backoffMs = 2_000L
                continue
            }

            val livedMs = System.currentTimeMillis() - startedAt
            if (livedMs > 30_000L) backoffMs = 2_000L
            log.info("Reconnecting in {} ms (reason={})", backoffMs, endReason)
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
        }
    }

    private fun handleVideoUnit(annexB: ByteArray) {
        val now = System.currentTimeMillis()
        lastFrameEpochMs.set(now)

        val configBlob = HevcNal.extractConfigBlob(annexB)
        if (configBlob != null) {
            currentConfigBlob = configBlob
        }
        val isKey = ringBuffer.pushVideo(annexB, now)

        // Fan out to Live WebSocket subscribers immediately.
        if (subscribers.isNotEmpty()) {
            val packet = NodeLiveFrame.encode(NodeLiveFrame.TYPE_VIDEO, annexB)
            for (sub in subscribers) {
                sub.offer(packet)
            }
        }

        // Periodically refresh preview JPEG on keyframes (at most once per 60s).
        if (isKey && now - lastPreviewEpochMs.get() >= PREVIEW_INTERVAL_MS) {
            lastPreviewEpochMs.set(now)
            val keyFrameForPreview = ringBuffer.latestKeyFrame()
            if (keyFrameForPreview != null) {
                parentScope?.launch(Dispatchers.IO) {
                    muxer.extractPreviewJpeg(keyFrameForPreview, previewFile())
                }
            }
        }

        // Feed active recorder according to mode.
        synchronized(clipLock) {
            when (mode) {
                RecordingMode.CONTINUOUS -> {
                    val segMs = config.storage.segmentMinutes.coerceIn(1, 60) * 60_000L
                    val existing = activeClip
                    if (existing != null && isKey && (now - existing.startEpochMs) >= segMs) {
                        finalizeActiveClipLocked()
                    }
                    if (activeClip == null && isKey) {
                        val writer = muxer.ClipWriter(startEpochMs = now)
                        val frame = prefixConfigIfNeeded(annexB)
                        writer.writeVideo(frame, now)
                        activeClip = writer
                        activeClipTrigger = "continuous"
                        recordingActive.set(true)
                    } else {
                        activeClip?.writeVideo(annexB, now)
                    }
                }

                RecordingMode.MOTION -> {
                    val maxClipMs = config.recording.motion.maxClipSeconds.coerceIn(30, 1800) * 1000L
                    if (now < motionDeadlineMs) {
                        val existing = activeClip
                        if (existing != null && isKey && (now - existing.startEpochMs) >= maxClipMs) {
                            finalizeActiveClipLocked()
                        }
                        if (activeClip == null && isKey) {
                            // Option B (or Option A if pre-buffer was empty when triggered)
                            val writer = muxer.ClipWriter(startEpochMs = now)
                            writer.writeVideo(prefixConfigIfNeeded(annexB), now)
                            activeClip = writer
                            recordingActive.set(true)
                            log.info("Motion clip recording started (kind={})", activeClipTrigger)
                        } else {
                            activeClip?.writeVideo(annexB, now)
                        }
                    } else if (activeClip != null) {
                        finalizeActiveClipLocked()
                    }
                }

                RecordingMode.SD_CONTINUOUS_HD_MOTION -> {
                    val isHdSession = activeStreamQuality == StreamQuality.HD
                    val maxLenMs = if (isHdSession) {
                        config.recording.motion.maxClipSeconds.coerceIn(30, 1800) * 1000L
                    } else {
                        config.storage.segmentMinutes.coerceIn(1, 60) * 60_000L
                    }
                    val existing = activeClip
                    if (existing != null && isKey && (now - existing.startEpochMs) >= maxLenMs) {
                        finalizeActiveClipLocked()
                    }
                    if (activeClip == null && isKey) {
                        val writer = muxer.ClipWriter(startEpochMs = now)
                        writer.writeVideo(prefixConfigIfNeeded(annexB), now)
                        activeClip = writer
                        if (!isHdSession) {
                            activeClipTrigger = "continuous_sd"
                        }
                        recordingActive.set(true)
                    } else {
                        activeClip?.writeVideo(annexB, now)
                    }
                }

                RecordingMode.SD_SYNC, RecordingMode.OFF -> Unit
            }
        }
    }

    private fun handleAudioFrame(alaw: ByteArray) {
        val now = System.currentTimeMillis()
        ringBuffer.pushAudio(alaw, now)
        if (subscribers.isNotEmpty()) {
            val packet = NodeLiveFrame.encode(NodeLiveFrame.TYPE_AUDIO, alaw)
            for (sub in subscribers) {
                sub.offer(packet)
            }
        }
        synchronized(clipLock) {
            activeClip?.writeAudio(alaw)
        }
    }

    private fun prefixConfigIfNeeded(annexB: ByteArray): ByteArray {
        val cfg = currentConfigBlob ?: return annexB
        return if (HevcNal.hasParameterSets(annexB)) annexB else cfg + annexB
    }

    private fun finalizeActiveClipLocked() {
        val clip = activeClip ?: return
        val trigger = activeClipTrigger
        activeClip = null
        recordingActive.set(false)
        // Finalize asynchronously on IO so the live stream reader is never stalled by ffmpeg.
        parentScope?.launch(Dispatchers.IO) {
            val targetRelPath = buildRecordingRelativePath(device.serial, clip.startEpochMs, clip.id)
            val targetFile = File(dataDir, targetRelPath)
            val finalized = clip.finalizeToMp4(targetFile)
            if (finalized != null) {
                db.insertRecording(
                    RecordingRow(
                        id = finalized.id,
                        serial = device.serial,
                        startTime = formatDateTime(finalized.startEpochMs),
                        endTime = formatDateTime(finalized.endEpochMs),
                        startEpochMs = finalized.startEpochMs,
                        durationSeconds = finalized.durationSeconds,
                        sizeBytes = finalized.sizeBytes,
                        triggerKind = trigger,
                        source = "node",
                        filePath = targetRelPath,
                        sdFileName = "",
                    ),
                )
                log.info(
                    "Saved MP4 clip {} ({}s, {} KB, trigger={})",
                    finalized.id,
                    finalized.durationSeconds,
                    finalized.sizeBytes / 1024,
                    trigger,
                )
            }
        }
    }

    private suspend fun runAlarmPoller() {
        val pollMs = config.recording.eventPollIntervalSeconds.coerceIn(3, 60) * 1000L
        var initialSyncDone = false
        while (parentScope?.isActive != false) {
            try {
                val fresh = ensureFreshDevice(device.serial, false)
                if (fresh != null) device = fresh
                val pms = device.code(ServiceCode.PMS)
                if (!pms.isNullOrBlank()) {
                    val now = LocalDateTime.now()
                    val from = if (!initialSyncDone) now.minusHours(24) else now.minusMinutes(10)
                    val events = alarmClient.query(
                        serial = device.serial,
                        pmsCode = pms,
                        ownerId = device.ownerId,
                        from = from,
                        to = now.plusMinutes(1),
                        pageSize = 50,
                    )
                    var newestMatchingKind: EventKind? = null
                    for (ev in events) {
                        val isNew = persistEvent(ev)
                        if (isNew && initialSyncDone && config.recording.motion.matches(ev.kind)) {
                            newestMatchingKind = ev.kind
                        }
                    }
                    if (newestMatchingKind != null) {
                        onMotionTrigger(newestMatchingKind)
                    }
                    initialSyncDone = true
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                log.debug("Alarm poll error: {}", err.message)
            }
            delay(pollMs)
        }
    }

    private fun persistEvent(ev: AlarmEvent): Boolean {
        val epochMs = ev.time?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
            ?: System.currentTimeMillis()
        val stableId = "${sanitize(device.serial)}_${NodeDatabase.sha256Hex(ev.id).take(16)}"
        val existing = db.getEvent(stableId)
        if (existing != null) return false

        var relImagePath = ""
        if (ev.imageUrl.isNotBlank()) {
            val candidateRel = "events/${sanitize(device.serial)}/$stableId.jpg"
            val target = File(dataDir, candidateRel)
            if (downloadSnapshot(ev.imageUrl, target)) {
                relImagePath = candidateRel
            }
        }

        return db.upsertEvent(
            EventRow(
                id = stableId,
                serial = device.serial,
                timeText = ev.timeText,
                epochMs = epochMs,
                kind = ev.kind.name,
                rawEvent = ev.rawEvent,
                channel = ev.channel,
                imagePath = relImagePath,
            ),
        )
    }

    private fun downloadSnapshot(url: String, target: File): Boolean {
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val bytes = resp.body?.bytes() ?: return false
                if (bytes.isEmpty()) return false
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
                true
            }
        }.getOrDefault(false)
    }

    private suspend fun runSdSyncLoop() {
        val intervalMs = config.recording.sdSyncIntervalMinutes.coerceIn(2, 120) * 60_000L
        while (parentScope?.isActive != false) {
            try {
                syncSdOnce()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                log.warn("SD sync pass failed: {}", err.message)
            }
            delay(intervalMs)
        }
    }

    private suspend fun syncSdOnce() {
        val fresh = ensureFreshDevice(device.serial, false)
        if (fresh != null) device = fresh
        if (device.code(ServiceCode.RPS).isNullOrBlank()) return

        val now = LocalDateTime.now()
        val conn = CameraConnection(
            device = device,
            status = statusClient,
            agent = agentClient,
            clientToken = clientToken,
        )
        val entries = try {
            conn.queryRecordings(now.minusHours(24), now)
        } finally {
            conn.close()
        }
        online.set(true)

        val missing = entries
            .filter { it.fileName.isNotBlank() && !db.hasSdRecording(device.serial, it.fileName) }
            .sortedBy { it.startTime }

        if (missing.isEmpty()) return
        log.info("SD sync found {} new recordings to pull", missing.size)

        for (entry in missing) {
            if (subscribers.isNotEmpty()) {
                // Yield to live viewers so we don't compete for camera sessions.
                break
            }
            val startEpoch = runCatching {
                LocalDateTime.parse(entry.startTime, AlarmClient.TIME_FORMAT)
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.getOrDefault(System.currentTimeMillis())

            val writer = muxer.ClipWriter(startEpochMs = startEpoch)
            val pbConn = CameraConnection(
                device = device,
                status = statusClient,
                agent = agentClient,
                clientToken = clientToken,
            )
            recordingActive.set(true)
            try {
                pbConn.runPlayback(
                    recording = entry,
                    onVideoUnit = { unit -> writer.writeVideo(unit, System.currentTimeMillis()) },
                    onAudioFrame = { alaw -> writer.writeAudio(alaw) },
                    onFirstFrame = { online.set(true) },
                )
            } finally {
                pbConn.close()
                recordingActive.set(false)
            }

            val relPath = buildRecordingRelativePath(device.serial, startEpoch, writer.id)
            val finalized = writer.finalizeToMp4(File(dataDir, relPath))
            if (finalized != null) {
                val trigger = if (entry.isMotion) "motion" else "sd_sync"
                db.insertRecording(
                    RecordingRow(
                        id = finalized.id,
                        serial = device.serial,
                        startTime = entry.startTime,
                        endTime = entry.endTime.ifBlank { formatDateTime(finalized.endEpochMs) },
                        startEpochMs = startEpoch,
                        durationSeconds = if (entry.durationSeconds > 0) entry.durationSeconds else finalized.durationSeconds,
                        sizeBytes = finalized.sizeBytes,
                        triggerKind = trigger,
                        source = "sd_sync",
                        filePath = relPath,
                        sdFileName = entry.fileName,
                    ),
                )
                log.info("Synced SD recording {} -> {}", entry.fileName, relPath)
            }
        }
    }

    private companion object {
        const val PREVIEW_INTERVAL_MS = 60_000L
        val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        val FILE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH-mm-ss")

        fun sanitize(raw: String): String = raw.replace(Regex("[^a-zA-Z0-9_-]"), "_")

        fun formatDateTime(epochMs: Long): String =
            AlarmClient.TIME_FORMAT.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

        fun buildRecordingRelativePath(serial: String, startEpochMs: Long, id: String): String {
            val zdt = Instant.ofEpochMilli(startEpochMs).atZone(ZoneId.systemDefault())
            val day = DAY_FORMAT.format(zdt)
            val time = FILE_TIME_FORMAT.format(zdt)
            return "recordings/${sanitize(serial)}/$day/${time}_$id.mp4"
        }
    }
}

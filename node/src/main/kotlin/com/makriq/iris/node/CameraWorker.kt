package com.makriq.iris.node

import com.makriq.iris.protocol.CameraConnection
import com.makriq.iris.protocol.StreamEndReason
import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.alarm.AlarmEvent
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.ams.ServiceCode
import com.makriq.iris.protocol.buildClientToken
import com.makriq.iris.protocol.media.HevcNal
import com.makriq.iris.protocol.node.NodeCameraDto
import com.makriq.iris.protocol.node.NodeDetectionBoxDto
import com.makriq.iris.protocol.node.NodeDetectionStatsDto
import com.makriq.iris.protocol.node.NodeLiveFrame
import com.makriq.iris.protocol.node.NodeLiveMeta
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiveSubscriber(
    val tokenName: String,
    @Volatile var requestedQuality: StreamQuality? = null,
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
    private val onNewEvent: (EventRow) -> Unit = {},
) {
    private val log = LoggerFactory.getLogger("CameraWorker[${device.serial.takeLast(6)}]")
    private val dataDir = File(config.storage.dir)
    private val zone: ZoneId = config.resolvedZoneId()
    private val mode: RecordingMode = config.effectiveMode(device.serial)
    private val quality: StreamQuality = config.effectiveQuality(device.serial)
    private val keepStreamAlive: Boolean = config.effectiveKeepStreamAlive(device.serial)
    private val detectionConfig: DetectionConfig = config.effectiveDetection(device.serial)
    private val localDetector: LocalDetector? = if (detectionConfig.mode != DetectionMode.ICSEE) {
        LocalDetector(
            serial = device.serial,
            config = detectionConfig,
            ffmpegBin = config.storage.ffmpegBin,
            onDetection = { event -> handleLocalDetection(event) },
        )
    } else {
        null
    }

    private val ringBuffer = GopRingBuffer(
        maxDurationMs = (config.recording.motion.preBufferSeconds.coerceIn(3, 60) * 1000L),
    )
    private val auxRingBuffer = GopRingBuffer(
        maxDurationMs = 4_000L,
        maxBytes = 8L * 1024 * 1024,
    )
    private val subscribers = CopyOnWriteArrayList<LiveSubscriber>()

    private val online = AtomicBoolean(false)
    private val auxOnline = AtomicBoolean(false)
    private val recordingActive = AtomicBoolean(false)
    private val lastFrameEpochMs = AtomicLong(0L)
    private val lastPreviewEpochMs = AtomicLong(0L)

    // Motion recording state (guarded by clipLock)
    private val clipLock = Any()
    private var activeClip: Mp4Muxer.ClipWriter? = null
    private var activeClipTrigger: String = "continuous"
    private var pendingMotionTrigger: String = "human"
    private var motionDeadlineMs: Long = 0L
    private var currentConfigBlob: ByteArray? = null

    @Volatile
    private var activeStreamQuality: StreamQuality =
        if (mode == RecordingMode.SD_CONTINUOUS_HD_MOTION) StreamQuality.SD else quality

    private val qualitySwitchRequested = AtomicBoolean(false)

    @Volatile
    private var activeConnection: CameraConnection? = null

    // On-demand independent Live stream when a viewer requests a different quality than recording.
    private val auxLock = Any()
    private val auxClientToken = buildClientToken("l_")

    @Volatile
    private var auxStreamQuality: StreamQuality? = null

    @Volatile
    private var auxConnection: CameraConnection? = null

    @Volatile
    private var auxFailedUntilMs: Long = 0L

    private var auxJob: Job? = null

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
            "Starting worker for '{}' ({}) mode={} quality={} keepStreamAlive={} detection={}",
            device.name,
            device.serial,
            mode,
            quality,
            keepStreamAlive,
            detectionConfig.mode.name.lowercase(),
        )
        localDetector?.start()
        streamJob = scope.launch(Dispatchers.IO) { runStreamSupervisor() }
        if (config.recording.effectiveSyncEvents ||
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
        localDetector?.stop()
        streamJob?.cancel()
        alarmJob?.cancel()
        sdSyncJob?.cancel()
        stopAuxStream()
        runCatching { activeConnection?.close() }
        subscribers.forEach { it.close() }
        subscribers.clear()
        synchronized(clipLock) {
            finalizeActiveClipLocked()
        }
    }

    fun detectionStatsDto(nowMs: Long = System.currentTimeMillis()): NodeDetectionStatsDto {
        val comparison = db.detectionComparisonCounts(
            serial = device.serial,
            sinceEpochMs = nowMs - 86_400_000L,
            matchWindowMs = detectionConfig.matchWindowSeconds * 1_000L,
        )
        val detector = localDetector
        return if (detector != null) {
            detector.snapshotStats(comparison)
        } else {
            NodeDetectionStatsDto(
                serial = device.serial,
                mode = detectionConfig.mode.name.lowercase(),
                lens = detectionConfig.lens.name.lowercase(),
                running = false,
                model = File(detectionConfig.modelParam).name.removeSuffix(".ncnn.param").removeSuffix(".param"),
                inputWidth = detectionConfig.inputWidth,
                inputHeight = detectionConfig.inputHeight,
                targetFps = detectionConfig.fps,
                confidenceThreshold = detectionConfig.confidence,
                icseeEvents24h = comparison.icseeEvents,
                localDetections24h = comparison.localDetections,
                matchedIcsee24h = comparison.matchedIcsee,
                localOnly24h = comparison.localOnly,
                icseeOnly24h = comparison.icseeOnly,
            )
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
            detectionMode = detectionConfig.mode.name.lowercase(),
            detectionActive = localDetector?.isHealthy() == true,
        )
    }

    fun subscribeLive(
        tokenName: String,
        requestedQuality: StreamQuality? = null,
    ): LiveSubscriber {
        val sub = LiveSubscriber(tokenName, requestedQuality)
        subscribers += sub
        deliverInitialGopAndMeta(sub)
        reconcileStreams()
        wakeSignal.trySend(Unit)
        return sub
    }

    fun updateSubscriberQuality(subscriber: LiveSubscriber, requestedQuality: StreamQuality) {
        subscriber.requestedQuality = requestedQuality
        deliverInitialGopAndMeta(subscriber)
        reconcileStreams()
        wakeSignal.trySend(Unit)
    }

    fun unsubscribeLive(subscriber: LiveSubscriber) {
        subscribers.remove(subscriber)
        subscriber.close()
        reconcileStreams()
    }

    private fun deliverInitialGopAndMeta(sub: LiveSubscriber, nowMs: Long = System.currentTimeMillis()) {
        val primaryQ = desiredStreamQuality(nowMs)
        val wantedQ = sub.requestedQuality
        val usePrimary = wantedQ == null || wantedQ == primaryQ || !isAuxAllowed(nowMs)
        if (usePrimary) {
            val effectiveQ = if (online.get()) activeStreamQuality else primaryQ
            sub.offer(buildMetaPacket(effectiveQ, nowMs))
            if (online.get() && effectiveQ == primaryQ) {
                replayGop(sub, ringBuffer)
            }
        } else {
            sub.offer(buildMetaPacket(wantedQ, nowMs))
            if (auxOnline.get() && auxStreamQuality == wantedQ) {
                replayGop(sub, auxRingBuffer)
            }
        }
    }

    private fun replayGop(sub: LiveSubscriber, buffer: GopRingBuffer) {
        for (chunk in buffer.snapshotLatestGop()) {
            when (chunk) {
                is GopRingBuffer.MediaChunk.Video -> sub.offer(NodeLiveFrame.encode(NodeLiveFrame.TYPE_VIDEO, chunk.bytes))
                is GopRingBuffer.MediaChunk.Audio -> sub.offer(NodeLiveFrame.encode(NodeLiveFrame.TYPE_AUDIO, chunk.bytes))
            }
        }
    }

    private fun reconcileStreams(nowMs: Long = System.currentTimeMillis()) {
        triggerQualitySwitchIfNeeded(nowMs)
        val wantedAux = desiredAuxQuality(nowMs)
        synchronized(auxLock) {
            if (wantedAux == null) {
                stopAuxStreamLocked()
            } else if (auxJob?.isActive != true || auxStreamQuality != wantedAux) {
                stopAuxStreamLocked()
                val scope = parentScope ?: return
                auxStreamQuality = wantedAux
                auxJob = scope.launch(Dispatchers.IO) { runAuxLiveStream(wantedAux) }
            }
        }
    }

    private fun stopAuxStream() = synchronized(auxLock) {
        stopAuxStreamLocked()
    }

    private fun stopAuxStreamLocked() {
        auxJob?.cancel()
        auxJob = null
        runCatching { auxConnection?.close() }
        auxConnection = null
        auxStreamQuality = null
        auxOnline.set(false)
        auxRingBuffer.clear()
    }

    private suspend fun runAuxLiveStream(targetQuality: StreamQuality) {
        log.info("Opening independent Live stream ({}) alongside primary ({})", targetQuality, activeStreamQuality)
        val fresh = ensureFreshDevice(device.serial, false)
        if (fresh != null) device = fresh
        if (device.code(ServiceCode.RPS).isNullOrBlank()) {
            markAuxFailed()
            return
        }

        val conn = CameraConnection(
            device = device,
            status = statusClient,
            agent = agentClient,
            clientToken = auxClientToken,
        )
        synchronized(auxLock) { auxConnection = conn }
        var gotFirstFrame = false
        try {
            val reason = conn.runLive(
                quality = targetQuality,
                onVideoUnit = { unit -> handleAuxVideoUnit(targetQuality, unit) },
                onAudioFrame = { alaw -> handleAuxAudioFrame(targetQuality, alaw) },
                onFirstFrame = {
                    gotFirstFrame = true
                    auxOnline.set(true)
                    broadcastMetaForQuality(targetQuality, isAux = true)
                    log.info("Independent Live stream connected ({})", targetQuality)
                },
            )
            if (!gotFirstFrame && reason != StreamEndReason.CANCELLED) {
                markAuxFailed()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Throwable) {
            log.warn("Independent Live stream ({}) unavailable ({}), falling back to shared stream", targetQuality, err.message)
            markAuxFailed()
        } finally {
            conn.close()
            synchronized(auxLock) {
                if (auxConnection === conn) {
                    auxConnection = null
                    auxStreamQuality = null
                }
            }
            auxOnline.set(false)
            auxRingBuffer.clear()
        }
    }

    internal fun markAuxFailed(nowMs: Long = System.currentTimeMillis()) {
        auxFailedUntilMs = nowMs + AUX_FALLBACK_COOLDOWN_MS
        // Hand waiting aux subscribers back to primary stream immediately.
        val primaryQ = desiredStreamQuality(nowMs)
        val willUpgrade = online.get() && primaryQ != activeStreamQuality
        for (sub in subscribers) {
            if (sub.requestedQuality != null && sub.requestedQuality != activeStreamQuality) {
                sub.offer(buildMetaPacket(if (willUpgrade) primaryQ else activeStreamQuality, nowMs))
                if (online.get() && !willUpgrade) {
                    replayGop(sub, ringBuffer)
                }
            }
        }
        triggerQualitySwitchIfNeeded(nowMs)
        wakeSignal.trySend(Unit)
    }

    private fun handleAuxVideoUnit(targetQuality: StreamQuality, annexB: ByteArray) {
        val now = System.currentTimeMillis()
        auxRingBuffer.pushVideo(annexB, now)
        if (subscribers.isEmpty()) return
        val packet = NodeLiveFrame.encode(NodeLiveFrame.TYPE_VIDEO, annexB)
        for (sub in subscribers) {
            if (sub.requestedQuality == targetQuality) {
                sub.offer(packet)
            }
        }
    }

    private fun handleAuxAudioFrame(targetQuality: StreamQuality, alaw: ByteArray) {
        val now = System.currentTimeMillis()
        auxRingBuffer.pushAudio(alaw, now)
        if (subscribers.isEmpty()) return
        val packet = NodeLiveFrame.encode(NodeLiveFrame.TYPE_AUDIO, alaw)
        for (sub in subscribers) {
            if (sub.requestedQuality == targetQuality) {
                sub.offer(packet)
            }
        }
    }

    private fun shouldReceivePrimary(sub: LiveSubscriber, nowMs: Long = System.currentTimeMillis()): Boolean {
        val req = sub.requestedQuality ?: return true
        if (req == activeStreamQuality) return true
        return !isAuxAllowed(nowMs)
    }

    private fun triggerQualitySwitchIfNeeded(nowMs: Long = System.currentTimeMillis()) {
        val conn = activeConnection ?: return
        val wanted = desiredStreamQuality(nowMs)
        if (wanted != activeStreamQuality) {
            log.info("Primary stream quality switch {} -> {}", activeStreamQuality, wanted)
            qualitySwitchRequested.set(true)
            runCatching { conn.close() }
        }
    }

    private fun buildMetaPacket(effectiveQuality: StreamQuality, nowMs: Long = System.currentTimeMillis()): ByteArray {
        val meta = NodeLiveMeta(
            quality = effectiveQuality.name,
            recordingMode = mode.name.lowercase(),
            qualityLocked = isQualityLockedToHd(nowMs),
        )
        return NodeLiveFrame.encode(
            NodeLiveFrame.TYPE_META,
            META_JSON.encodeToString(NodeLiveMeta.serializer(), meta).toByteArray(Charsets.UTF_8),
        )
    }

    private fun broadcastMetaForQuality(effectiveQuality: StreamQuality, isAux: Boolean) {
        if (subscribers.isEmpty()) return
        val now = System.currentTimeMillis()
        val packet = buildMetaPacket(effectiveQuality, now)
        for (sub in subscribers) {
            val matches = if (isAux) {
                sub.requestedQuality == effectiveQuality
            } else {
                shouldReceivePrimary(sub, now)
            }
            if (matches) sub.offer(packet)
        }
    }

    fun disconnectTokenSubscribers(tokenName: String) {
        val doomed = subscribers.filter { it.tokenName == tokenName }
        for (sub in doomed) {
            subscribers.remove(sub)
            sub.close()
        }
        reconcileStreams()
    }

    fun sendPtz(direction: PtzDirection, step: Int, start: Boolean): Boolean {
        val conn = activeConnection ?: auxConnection ?: return false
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
                    pendingMotionTrigger = kind.name.lowercase()
                    if (activeStreamQuality == StreamQuality.HD) {
                        // Already recording HD: update active clip trigger.
                        activeClipTrigger = pendingMotionTrigger
                    } else {
                        // Keep open SD clip labeled continuous_sd; HD clip picks up pendingMotionTrigger.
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

    private fun recordingRequiredQuality(nowMs: Long = System.currentTimeMillis()): StreamQuality? {
        val inMotion = synchronized(clipLock) { nowMs < motionDeadlineMs }
        return when (mode) {
            RecordingMode.SD_CONTINUOUS_HD_MOTION -> if (inMotion) StreamQuality.HD else StreamQuality.SD
            RecordingMode.CONTINUOUS -> quality
            RecordingMode.MOTION -> if (keepStreamAlive || inMotion) quality else null
            RecordingMode.SD_SYNC, RecordingMode.OFF -> null
        }
    }

    internal fun isAuxAllowed(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs >= auxFailedUntilMs

    /** Locked to HD only when camera refused a second stream and recording currently requires HD. */
    internal fun isQualityLockedToHd(nowMs: Long = System.currentTimeMillis()): Boolean =
        !isAuxAllowed(nowMs) && recordingRequiredQuality(nowMs) == StreamQuality.HD

    /**
     * Desired quality for the primary (recording) stream.
     * When independent Live streaming is available, recording stays untouched at its own quality;
     * if the camera rejects a second connection, falls back cleanly to upgrading the shared stream.
     */
    internal fun desiredStreamQuality(nowMs: Long = System.currentTimeMillis()): StreamQuality {
        val recQuality = recordingRequiredQuality(nowMs)
        val subRequests = subscribers.mapNotNull { it.requestedQuality }
        if (recQuality != null) {
            if (isAuxAllowed(nowMs)) return recQuality
            if (subRequests.any { it == StreamQuality.HD }) return StreamQuality.HD
            return recQuality
        }
        // Recording is idle/off: primary stream itself serves the requested Live quality directly.
        if (subRequests.any { it == StreamQuality.HD }) return StreamQuality.HD
        if (subRequests.any { it == StreamQuality.SD }) return StreamQuality.SD
        return quality
    }

    /** Returns the quality needed on the independent auxiliary Live stream, or null if primary covers everyone. */
    internal fun desiredAuxQuality(nowMs: Long = System.currentTimeMillis()): StreamQuality? {
        if (!isAuxAllowed(nowMs)) return null
        val primaryQ = desiredStreamQuality(nowMs)
        return subscribers.mapNotNull { it.requestedQuality }.firstOrNull { it != primaryQ }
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
                    if (desiredStreamQuality(now) != sessionQuality) {
                        val wanted = desiredStreamQuality(now)
                        log.info("Transitioning stream quality {} -> {}", sessionQuality, wanted)
                        qualitySwitchRequested.set(true)
                        conn.close()
                        break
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
                        broadcastMetaForQuality(sessionQuality, isAux = false)
                        reconcileStreams()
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
                localDetector?.onStreamReset()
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
        localDetector?.offerVideoUnit(if (isKey) prefixConfigIfNeeded(annexB) else annexB, isKey)

        // Fan out to Live WebSocket subscribers served by the primary stream.
        if (subscribers.isNotEmpty()) {
            val packet = NodeLiveFrame.encode(NodeLiveFrame.TYPE_VIDEO, annexB)
            for (sub in subscribers) {
                if (shouldReceivePrimary(sub, now)) {
                    sub.offer(packet)
                }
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
                        activeClipTrigger = if (isHdSession) pendingMotionTrigger else "continuous_sd"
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
                if (shouldReceivePrimary(sub, now)) {
                    sub.offer(packet)
                }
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
            val targetRelPath = buildRecordingRelativePath(device.serial, clip.startEpochMs, clip.id, zone)
            val targetFile = File(dataDir, targetRelPath)
            val finalized = clip.finalizeToMp4(targetFile)
            if (finalized != null) {
                db.insertRecording(
                    RecordingRow(
                        id = finalized.id,
                        serial = device.serial,
                        startTime = formatDateTime(finalized.startEpochMs, zone),
                        endTime = formatDateTime(finalized.endEpochMs, zone),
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
        val pollMs = config.recording.effectiveEventPollIntervalSeconds.coerceIn(3, 60) * 1000L
        var initialSyncDone = false
        while (parentScope?.isActive != false) {
            try {
                val fresh = ensureFreshDevice(device.serial, false)
                if (fresh != null) device = fresh
                val pms = device.code(ServiceCode.PMS)
                if (!pms.isNullOrBlank()) {
                    val now = LocalDateTime.now(zone)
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
                    val matchWindowMs = detectionConfig.matchWindowSeconds * 1_000L
                    for (ev in events) {
                        val isPersonOrMotion = ev.kind == EventKind.HUMAN || ev.kind == EventKind.MOTION
                        if (detectionConfig.mode == DetectionMode.LOCAL && isPersonOrMotion) {
                            // Local detector owns HUMAN/MOTION alerts and HD recording triggers.
                            continue
                        }
                        val savedRow = persistEvent(ev)
                        if (savedRow != null) {
                            if (detectionConfig.mode == DetectionMode.COMPARE && isPersonOrMotion) {
                                db.linkUnmatchedDetectionsToIcseeEvent(
                                    serial = device.serial,
                                    icseeEventId = savedRow.id,
                                    eventEpochMs = savedRow.epochMs,
                                    windowMs = matchWindowMs,
                                )
                            }
                            if (initialSyncDone) {
                                runCatching { onNewEvent(savedRow) }
                                if (detectionConfig.mode != DetectionMode.LOCAL && config.recording.motion.matches(ev.kind)) {
                                    newestMatchingKind = ev.kind
                                }
                            }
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

    private fun persistEvent(ev: AlarmEvent): EventRow? {
        val epochMs = ev.time?.atZone(zone)?.toInstant()?.toEpochMilli()
            ?: System.currentTimeMillis()
        val stableId = "${sanitize(device.serial)}_${NodeDatabase.sha256Hex(ev.id).take(16)}"
        val existing = db.getEvent(stableId)
        if (existing != null) return null

        var relImagePath = ""
        if (ev.imageUrl.isNotBlank()) {
            val candidateRel = "events/${sanitize(device.serial)}/$stableId.jpg"
            val target = File(dataDir, candidateRel)
            if (downloadSnapshot(ev.imageUrl, target)) {
                relImagePath = candidateRel
            }
        }

        val row = EventRow(
            id = stableId,
            serial = device.serial,
            timeText = ev.timeText,
            epochMs = epochMs,
            kind = ev.kind.name,
            rawEvent = ev.rawEvent,
            channel = ev.channel,
            imagePath = relImagePath,
        )
        return if (db.upsertEvent(row)) row else null
    }

    private fun isMotionRecordingActive(nowMs: Long): Boolean = synchronized(clipLock) {
        when (mode) {
            RecordingMode.SD_CONTINUOUS_HD_MOTION ->
                activeStreamQuality == StreamQuality.HD || nowMs < motionDeadlineMs
            RecordingMode.MOTION -> activeClip != null || nowMs < motionDeadlineMs
            RecordingMode.CONTINUOUS, RecordingMode.SD_SYNC, RecordingMode.OFF -> false
        }
    }

    internal fun handleLocalDetection(event: LocalDetectionEvent) {
        if (detectionConfig.mode == DetectionMode.LOCAL) {
            // Switch SD->HD only on alert events (past cooldown); during cooldown only extend
            // an already-active motion/HD window so repeated noise cannot thrash the stream.
            if (event.emitAlert || isMotionRecordingActive(event.epochMs)) {
                onMotionTrigger(EventKind.HUMAN, nowMs = event.epochMs)
            }
        }
        if (!event.emitAlert) return

        val scope = parentScope ?: return
        scope.launch(Dispatchers.IO) {
            persistLocalDetection(event)
        }
    }

    private fun persistLocalDetection(event: LocalDetectionEvent) {
        val safeSerial = sanitize(device.serial)
        val detId = "${safeSerial}_loc_${NodeDatabase.sha256Hex("${event.epochMs}:${event.maxConfidence}").take(16)}"
        val timeText = formatDateTime(event.epochMs, zone)
        val boxesJson = META_JSON.encodeToString(ListSerializer(NodeDetectionBoxDto.serializer()), event.boxes)
        val lensName = event.lens.name.lowercase()
        val modeName = detectionConfig.mode.name.lowercase()
        val modelName = File(detectionConfig.modelParam).name.removeSuffix(".ncnn.param").removeSuffix(".param")

        val relImgPath = if (event.rgbFrame != null && detectionConfig.saveSnapshots) {
            val subdir = if (detectionConfig.mode == DetectionMode.LOCAL) "events" else "detections"
            val candidateRel = "$subdir/$safeSerial/$detId.jpg"
            val target = File(dataDir, candidateRel)
            val pixels = if (detectionConfig.annotateSnapshots) {
                DetectionAnnotator.drawBoxes(event.rgbFrame, event.frameWidth, event.frameHeight, event.boxes)
            } else {
                event.rgbFrame
            }
            if (DetectionAnnotator.encodeRgbToJpeg(config.storage.ffmpegBin, pixels, event.frameWidth, event.frameHeight, target)) {
                candidateRel
            } else {
                ""
            }
        } else {
            ""
        }

        val matchWindowMs = detectionConfig.matchWindowSeconds * 1_000L
        val matchedIcsee = db.findNearestIcseeEvent(device.serial, event.epochMs, matchWindowMs)?.id
        val eventId = if (detectionConfig.mode == DetectionMode.LOCAL) detId else null

        db.insertLocalDetection(
            LocalDetectionRow(
                id = detId,
                serial = device.serial,
                timeText = timeText,
                epochMs = event.epochMs,
                mode = modeName,
                lens = lensName,
                confidence = event.maxConfidence,
                boxCount = event.boxes.size,
                boxesJson = boxesJson,
                imagePath = relImgPath,
                matchedIcseeEventId = matchedIcsee,
                eventId = eventId,
            ),
        )

        if (detectionConfig.mode == DetectionMode.LOCAL) {
            val confLabel = String.format(Locale.US, "%.2f", event.maxConfidence)
            val row = EventRow(
                id = detId,
                serial = device.serial,
                timeText = timeText,
                epochMs = event.epochMs,
                kind = EventKind.HUMAN.name,
                rawEvent = "local:$modelName:$lensName:$confLabel",
                channel = 0,
                imagePath = relImgPath,
                source = "local",
                confidence = event.maxConfidence,
                metadataJson = boxesJson,
            )
            if (db.upsertEvent(row)) {
                runCatching { onNewEvent(row) }
            }
            log.info(
                "Local person event {} ({} boxes, maxConf={}, lens={})",
                detId,
                event.boxes.size,
                confLabel,
                lensName,
            )
        } else {
            log.info(
                "Compare local detection {} ({} boxes, maxConf={}, matchedIcsee={})",
                detId,
                event.boxes.size,
                String.format(Locale.US, "%.2f", event.maxConfidence),
                matchedIcsee ?: "none",
            )
        }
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
                    .atZone(zone).toInstant().toEpochMilli()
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

            val relPath = buildRecordingRelativePath(device.serial, startEpoch, writer.id, zone)
            val finalized = writer.finalizeToMp4(File(dataDir, relPath))
            if (finalized != null) {
                val trigger = if (entry.isMotion) "motion" else "sd_sync"
                db.insertRecording(
                    RecordingRow(
                        id = finalized.id,
                        serial = device.serial,
                        startTime = entry.startTime,
                        endTime = entry.endTime.ifBlank { formatDateTime(finalized.endEpochMs, zone) },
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
        const val AUX_FALLBACK_COOLDOWN_MS = 120_000L
        val META_JSON = Json { encodeDefaults = true }
        val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        val FILE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH-mm-ss")

        fun sanitize(raw: String): String = raw.replace(Regex("[^a-zA-Z0-9_-]"), "_")

        fun formatDateTime(epochMs: Long, zone: ZoneId): String =
            AlarmClient.TIME_FORMAT.format(Instant.ofEpochMilli(epochMs).atZone(zone))

        fun buildRecordingRelativePath(serial: String, startEpochMs: Long, id: String, zone: ZoneId): String {
            val zdt = Instant.ofEpochMilli(startEpochMs).atZone(zone)
            val day = DAY_FORMAT.format(zdt)
            val time = FILE_TIME_FORMAT.format(zdt)
            return "recordings/${sanitize(serial)}/$day/${time}_$id.mp4"
        }
    }
}

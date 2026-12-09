package com.makriq.iris.media

import android.content.Context
import android.util.Log
import android.view.Surface
import com.makriq.iris.core.AppError
import com.makriq.iris.core.toAppError
import com.makriq.iris.data.AppContainer
import com.makriq.iris.protocol.CameraConnection
import com.makriq.iris.protocol.StreamEndReason
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.RecordingEntry
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong

sealed interface PlayPhase {
    data object Idle : PlayPhase
    data class Connecting(val stage: String) : PlayPhase
    data object Streaming : PlayPhase
    data object Paused : PlayPhase
    data object PlaybackFinished : PlayPhase
    data class Failed(val error: AppError) : PlayPhase
}

data class PlaybackState(
    val phase: PlayPhase = PlayPhase.Idle,
    val quality: StreamQuality = StreamQuality.HD,
    val fps: Int = 0,
    val kbps: Int = 0,
    val resolution: String? = null,
    val videoAspect: Float? = null,
    val isDualLensVertical: Boolean = false,
    val audioOn: Boolean = true,
    val ptzActive: PtzDirection? = null,
    val recording: RecordingEntry? = null,
) {
    val isLive: Boolean get() = recording == null
}

private data class PtzCommand(val direction: PtzDirection, val start: Boolean)

/**
 * Lifecycle-aware camera stream controller.
 *
 * Guarantees serialized start/stop transitions (no concurrent old+new decoders),
 * ordered PTZ execution via a dedicated [Channel], automatic authcode refresh on
 * stale sessions, true instantaneous KB/s telemetry, and clean Live <-> Archive switching.
 */
class LivePlayer(
    context: Context,
    private val container: AppContainer,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val decoder = HevcDecoder(
        onSizeChanged = { size ->
            _state.update {
                it.copy(
                    resolution = "${size.width}×${size.height}",
                    videoAspect = size.aspectRatio,
                    isDualLensVertical = size.height > size.width && size.width > 0,
                )
            }
        },
        onFirstFrameRendered = {
            serial?.let { container.cameraStatus.markOnline(it) }
            _state.update {
                it.copy(phase = PlayPhase.Streaming, quality = desiredQuality)
            }
        },
    )
    private val audio = AudioSink(context, scope)

    private val lifecycleMutex = Mutex()
    private val ptzChannel = Channel<PtzCommand>(capacity = Channel.UNLIMITED)

    private var serial: String? = null
    private var desiredQuality: StreamQuality = container.settings.quality.value
    private var desiredRecording: RecordingEntry? = null
    private var isForegroundPaused = false

    @Volatile
    private var activeConnection: CameraConnection? = null
    private var streamJob: Job? = null
    private var tickerJob: Job? = null

    private val frameCounter = AtomicLong(0)
    private val byteCounter = AtomicLong(0)

    init {
        // Dedicated sequential PTZ consumer so "stop" can never overtake "start".
        scope.launch(Dispatchers.IO) {
            for (cmd in ptzChannel) {
                runCatching {
                    activeConnection?.ptz(cmd.direction, PTZ_STEP, cmd.start)
                }.onFailure { Log.w(TAG, "PTZ command failed: $cmd", it) }
            }
        }
    }

    fun attachSurface(surface: Surface?) {
        if (surface == null) decoder.detach() else decoder.attach(surface)
    }

    fun open(serial: String, quality: StreamQuality) {
        this.serial = serial
        this.desiredQuality = quality
        this.desiredRecording = null
        this.isForegroundPaused = false
        restartStream()
    }

    fun playRecording(recording: RecordingEntry) {
        this.desiredRecording = recording
        this.isForegroundPaused = false
        restartStream()
    }

    fun returnToLive() {
        if (desiredRecording == null && _state.value.phase is PlayPhase.Streaming) return
        this.desiredRecording = null
        this.isForegroundPaused = false
        restartStream()
    }

    fun setQuality(quality: StreamQuality) {
        if (quality == desiredQuality && desiredRecording == null && _state.value.phase is PlayPhase.Streaming) return
        container.settings.setQuality(quality)
        desiredQuality = quality
        desiredRecording = null
        restartStream()
    }

    fun retry() {
        isForegroundPaused = false
        restartStream()
    }

    fun toggleAudio() {
        audio.isMuted = !audio.isMuted
        _state.update { it.copy(audioOn = !audio.isMuted) }
    }

    fun ptz(direction: PtzDirection, pressed: Boolean) {
        _state.update { it.copy(ptzActive = if (pressed) direction else null) }
        ptzChannel.trySend(PtzCommand(direction, pressed))
    }

    /** Stops network & decoding when the app goes to background. */
    fun onBackground() {
        if (isForegroundPaused) return
        isForegroundPaused = true
        scope.launch {
            lifecycleMutex.withLock {
                stopStreamLocked()
                _state.update { it.copy(phase = PlayPhase.Paused, fps = 0, kbps = 0) }
            }
        }
    }

    /** Resumes automatically when returning to foreground. */
    fun onForeground() {
        if (!isForegroundPaused || serial == null) return
        isForegroundPaused = false
        restartStream()
    }

    /** Loads SD recordings using the active connection if available (never swallows errors). */
    suspend fun loadRecordings(day: LocalDate): Result<List<RecordingEntry>> {
        val targetSerial = serial ?: return Result.failure(IllegalStateException("Камера не выбрана"))
        val from = day.atStartOfDay()
        val to = day.atTime(23, 59, 59)
        return runCatching {
            val active = activeConnection
            if (active != null) {
                active.queryRecordings(from, to)
            } else {
                val fresh = container.account.ensureFreshDevice(targetSerial)
                    ?: error("Камера не найдена в аккаунте")
                CameraConnection(
                    device = fresh,
                    status = container.status,
                    agent = container.agent,
                    clientToken = container.clientToken,
                ).queryRecordings(from, to)
            }
        }
    }

    fun release() {
        ptzChannel.close()
        scope.launch {
            lifecycleMutex.withLock {
                stopStreamLocked()
                decoder.release()
                _state.value = PlaybackState()
            }
        }
    }

    private fun restartStream() {
        val targetSerial = serial ?: return
        val quality = desiredQuality
        val recording = desiredRecording
        scope.launch {
            lifecycleMutex.withLock {
                stopStreamLocked()
                decoder.resetForNewStream()
                _state.value = PlaybackState(
                    phase = PlayPhase.Connecting(if (recording != null) "Подготовка записи" else "Подключение"),
                    quality = quality,
                    audioOn = !audio.isMuted,
                    recording = recording,
                )
                streamJob = scope.launch(Dispatchers.IO) {
                    runSessionLoop(targetSerial, quality, recording)
                }
            }
        }
    }

    private suspend fun stopStreamLocked() {
        tickerJob?.cancel()
        tickerJob = null
        activeConnection?.close()
        activeConnection = null
        streamJob?.cancelAndJoin()
        streamJob = null
        audio.stop()
    }

    private suspend fun runSessionLoop(
        targetSerial: String,
        quality: StreamQuality,
        recording: RecordingEntry?,
    ) {
        var attempt = 0
        while (scope.isActive && !isForegroundPaused) {
            attempt++
            // Refresh stale service codes before attempt 1 (if >4h old), or force refresh on retry!
            val device: CameraDevice? = container.account.ensureFreshDevice(
                serial = targetSerial,
                force = attempt > 1,
            )
            if (device == null) {
                _state.update {
                    it.copy(phase = PlayPhase.Failed(AppError("Камера не найдена", "Обновите список камер.")))
                }
                return
            }

            val connection = try {
                CameraConnection(
                    device = device,
                    status = container.status,
                    agent = container.agent,
                    clientToken = container.clientToken,
                    onStage = { stage ->
                        _state.update { current ->
                            if (current.phase is PlayPhase.Streaming) current
                            else current.copy(phase = PlayPhase.Connecting(stage))
                        }
                    },
                )
            } catch (err: Throwable) {
                _state.update { it.copy(phase = PlayPhase.Failed(err.toAppError())) }
                return
            }

            activeConnection = connection
            frameCounter.set(0)
            byteCounter.set(0)
            audio.start()
            startTelemetryTicker()

            val onVideo: (ByteArray) -> Unit = { unit ->
                byteCounter.addAndGet(unit.size.toLong())
                decoder.submit(unit)
                frameCounter.incrementAndGet()
            }
            val onAudio: (ByteArray) -> Unit = { alaw -> audio.enqueueAlaw(alaw) }
            val onFirstFrame: () -> Unit = {
                container.cameraStatus.markOnline(targetSerial)
                _state.update { current ->
                    if (current.phase is PlayPhase.Streaming) current
                    else current.copy(phase = PlayPhase.Connecting("Декодирование кадра"))
                }
            }

            val result = try {
                if (recording != null) {
                    Result.success(connection.runPlayback(recording, onVideo, onAudio, onFirstFrame))
                } else {
                    Result.success(connection.runLive(quality, onVideo, onAudio, onFirstFrame))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                Result.failure(err)
            } finally {
                tickerJob?.cancel()
                tickerJob = null
                audio.stop()
                connection.close()
                if (activeConnection === connection) activeConnection = null
            }

            if (!scope.isActive || isForegroundPaused) return

            val endReason = result.getOrNull()
            if (endReason == StreamEndReason.CANCELLED) return
            if (endReason == StreamEndReason.END_OF_RECORDING) {
                _state.update { it.copy(phase = PlayPhase.PlaybackFinished, fps = 0, kbps = 0) }
                return
            }

            val err = result.exceptionOrNull()
            val appError = err?.toAppError() ?: AppError(
                title = "Поток прервался",
                detail = "Камера перестала отправлять кадры. Попробуйте подключиться снова.",
            )
            Log.w(TAG, "Stream ended (attempt $attempt): ${appError.technical ?: endReason}", err)

            if (!appError.retryable || attempt >= MAX_ATTEMPTS) {
                _state.update { it.copy(phase = PlayPhase.Failed(appError), fps = 0, kbps = 0) }
                return
            }

            _state.update {
                it.copy(phase = PlayPhase.Connecting("Переподключение ($attempt/$MAX_ATTEMPTS)"), fps = 0, kbps = 0)
            }
            delay(RECONNECT_DELAY_MS * attempt)
        }
    }

    private fun startTelemetryTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Default) {
            var lastFrames = 0L
            var lastBytes = 0L
            while (isActive) {
                delay(1_000L)
                val frames = frameCounter.get()
                val bytes = byteCounter.get()
                val fps = (frames - lastFrames).toInt().coerceAtLeast(0)
                val kbps = ((bytes - lastBytes) / 1024L).toInt().coerceAtLeast(0)
                lastFrames = frames
                lastBytes = bytes
                _state.update { current ->
                    if (current.phase is PlayPhase.Streaming) {
                        current.copy(fps = fps, kbps = kbps)
                    } else {
                        current
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "IrisLivePlayer"
        const val MAX_ATTEMPTS = 3
        const val RECONNECT_DELAY_MS = 1_500L
        const val PTZ_STEP = 3
    }
}

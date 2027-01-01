package com.makriq.iris.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.makriq.iris.core.AppError
import com.makriq.iris.core.toAppError
import com.makriq.iris.data.AppContainer
import com.makriq.iris.data.NodeClient
import com.makriq.iris.protocol.CameraConnection
import com.makriq.iris.protocol.StreamEndReason
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.RecordingEntry
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withContext
import okhttp3.WebSocket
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
    val qualityLocked: Boolean = false,
    val fps: Int = 0,
    val kbps: Int = 0,
    val resolution: String? = null,
    val videoAspect: Float? = null,
    val isDualLensVertical: Boolean = false,
    val audioOn: Boolean = true,
    val ptzActive: PtzDirection? = null,
    val recording: RecordingEntry? = null,
    val nodeRecordingId: String? = null,
    val clipStartMs: Long = 0L,
    val nextStartMs: Long? = null,
    val isCurrentPinned: Boolean = false,
    val isSeekable: Boolean = false,
    val isMediaPaused: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1f,
    val automaticSpeed: Boolean = false,
    val hasNextArchive: Boolean = false,
    val infoMessage: String? = null,
) {
    val isLive: Boolean get() = recording == null && nodeRecordingId == null
}

/** Stacked vertical dual-lens frames have height > width (e.g. 2304×2592 → aspect ≈ 0.89). */
internal fun isDualLensVerticalAspect(aspect: Float?): Boolean =
    aspect != null && aspect.isFinite() && aspect > 0f && aspect < 1f

data class ArchiveItem(
    val entry: RecordingEntry,
    val nodeRecordingId: String? = null,
    val triggerKind: String? = null,
    val sizeBytes: Long = 0L,
    val startEpochMs: Long = 0L,
    val pinned: Boolean = false,
) {
    val isNodeRecording: Boolean get() = nodeRecordingId != null
}

private data class PtzCommand(val direction: PtzDirection, val start: Boolean)

/**
 * Lifecycle-aware camera stream controller supporting both:
 * - Direct iCSee 6611 TCP streams & SD card playback
 * - Iris Node WebSocket live restreams (with dynamic HD/SD quality switching)
 *   and HTTP-Range MP4 archive playback via Media3 [ExoPlayer] (with speed control,
 *   pinning, initial seek from events, and automatic next-clip playback).
 */
class LivePlayer(
    private val context: Context,
    private val container: AppContainer,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())

    private val decoder = HevcDecoder(
        onSizeChanged = { size ->
            if (size.width > 0 && size.height > 0) {
                val aspect = size.aspectRatio
                serial?.let { container.settings.setCameraVideoAspect(it, aspect) }
                _state.update {
                    it.copy(
                        resolution = "${size.width}×${size.height}",
                        videoAspect = aspect,
                        isDualLensVertical = isDualLensVerticalAspect(aspect),
                    )
                }
            }
        },
        onFirstFrameRendered = {
            serial?.let { container.cameraStatus.markOnline(it) }
            _state.update {
                it.copy(phase = PlayPhase.Streaming)
            }
        },
    )
    private val audio = AudioSink(context, scope)

    private val lifecycleMutex = Mutex()
    private val ptzChannel = Channel<PtzCommand>(capacity = Channel.UNLIMITED)

    private var serial: String? = null
    private var desiredQuality: StreamQuality = container.settings.quality.value
    private var desiredArchive: ArchiveItem? = null
    private var desiredInitialSeekMs: Long = 0L
    private var archivePlaylist: List<ArchiveItem> = emptyList()
    private var currentSpeed: Float = 1f
    private var automaticSpeed = false
    private var resumePaused = false
    private var isForegroundPaused = false

    @Volatile
    private var currentSurface: Surface? = null

    @Volatile
    private var activeConnection: CameraConnection? = null

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var exoPlayer: ExoPlayer? = null

    private var streamJob: Job? = null
    private var tickerJob: Job? = null

    private val frameCounter = AtomicLong(0)
    private val byteCounter = AtomicLong(0)

    init {
        scope.launch(Dispatchers.IO) {
            for (cmd in ptzChannel) {
                val targetSerial = serial ?: continue
                val node = container.account.currentNodeClient
                runCatching {
                    if (node != null) {
                        node.sendPtz(targetSerial, cmd.direction, PTZ_STEP, cmd.start)
                    } else {
                        activeConnection?.ptz(cmd.direction, PTZ_STEP, cmd.start)
                    }
                }.onFailure { Log.w(TAG, "PTZ command failed: $cmd", it) }
            }
        }
    }

    fun attachSurface(surface: Surface?) {
        currentSurface = surface
        val exo = exoPlayer
        if (exo != null) {
            mainHandler.post { exo.setVideoSurface(surface) }
        } else {
            if (surface == null) decoder.detach() else decoder.attach(surface)
        }
    }

    fun open(
        serial: String,
        quality: StreamQuality,
        initialRecordingId: String? = null,
        initialSeekMs: Long = 0L,
        initialArchive: ArchiveItem? = null,
        initialPlaylist: List<ArchiveItem> = emptyList(),
    ) {
        val previousSerial = this.serial
        this.serial = serial
        this.desiredQuality = quality
        this.isForegroundPaused = false
        when {
            initialArchive != null -> {
                this.desiredArchive = initialArchive
                this.desiredInitialSeekMs = initialSeekMs.coerceAtLeast(0L)
                this.archivePlaylist = initialPlaylist
                    .sortedBy { it.startEpochMs.takeIf { ts -> ts > 0L } ?: Long.MAX_VALUE }
            }
            !initialRecordingId.isNullOrBlank() && container.account.currentNodeClient != null -> {
                this.desiredArchive = ArchiveItem(
                    entry = RecordingEntry(
                        fileName = "$initialRecordingId.mp4",
                        startTime = "",
                        endTime = "",
                        durationSeconds = 0,
                        channel = 0,
                        fileLength = 0L,
                    ),
                    nodeRecordingId = initialRecordingId,
                )
                this.desiredInitialSeekMs = initialSeekMs.coerceAtLeast(0L)
                this.archivePlaylist = emptyList()
            }
            else -> {
                this.desiredArchive = null
                this.desiredInitialSeekMs = 0L
                this.archivePlaylist = emptyList()
            }
        }
        val cachedAspect = container.settings.cameraVideoAspect(serial)
            ?: if (previousSerial == serial) _state.value.videoAspect else null
        val archive = this.desiredArchive
        val isNodeMp4 = container.account.currentNodeClient != null && archive?.nodeRecordingId != null
        _state.value = PlaybackState(
            phase = PlayPhase.Connecting(if (archive != null) "Загрузка записи" else "Подключение"),
            quality = quality,
            videoAspect = cachedAspect,
            isDualLensVertical = isDualLensVerticalAspect(cachedAspect),
            audioOn = !audio.isMuted,
            recording = archive?.entry,
            nodeRecordingId = archive?.nodeRecordingId,
            clipStartMs = archive?.startEpochMs ?: 0L,
            positionMs = desiredInitialSeekMs,
            isCurrentPinned = archive?.pinned ?: false,
            isSeekable = isNodeMp4,
            durationMs = (archive?.entry?.durationSeconds ?: 0) * 1000L,
            playbackSpeed = currentSpeed,
            hasNextArchive = isNodeMp4 && findNextArchiveItem() != null,
        )
        restartStream()
    }

    fun playArchive(
        item: ArchiveItem,
        initialSeekMs: Long = 0L,
        playlist: List<ArchiveItem> = archivePlaylist,
    ) {
        this.desiredArchive = item
        this.desiredInitialSeekMs = initialSeekMs.coerceAtLeast(0L)
        if (playlist.isNotEmpty()) {
            this.archivePlaylist = playlist.sortedBy { it.startEpochMs.takeIf { ts -> ts > 0L } ?: Long.MAX_VALUE }
        }
        this.isForegroundPaused = false
        restartStream()
    }

    fun updatePlaylist(items: List<ArchiveItem>) {
        archivePlaylist = items
        val current = desiredArchive ?: return
        val resolved = items.find { it.nodeRecordingId == current.nodeRecordingId } ?: return
        desiredArchive = resolved
        _state.update {
            it.copy(
                recording = resolved.entry,
                clipStartMs = resolved.startEpochMs,
                isCurrentPinned = resolved.pinned,
                hasNextArchive = findNextArchiveItem() != null,
            )
        }
        val exo = exoPlayer ?: return
        val node = container.account.currentNodeClient ?: return
        val ended = exo.playbackState == Player.STATE_ENDED
        if (queueNext(exo, node) && ended) {
            exo.seekToNextMediaItem()
            exo.prepare()
        } else if (ended) {
            _state.update { it.copy(nextStartMs = findNextArchiveItem()?.startEpochMs) }
        }
    }

    private fun NodeClient.media(id: String) =
        MediaItem.Builder().setMediaId(id).setUri(recordingUrl(id)).build()

    // Keep one segment buffered ahead. Long outages require an explicit jump.
    private fun queueNext(player: ExoPlayer, node: NodeClient): Boolean {
        if (player.mediaItemCount == 0 || player.hasNextMediaItem()) return false
        val current = desiredArchive ?: return false
        val next = findNextArchiveItem()?.takeIf { it.follows(current) } ?: return false
        player.addMediaItem(node.media(next.nodeRecordingId ?: return false))
        return true
    }

    fun seekArchive(item: ArchiveItem, offset: Long) {
        val exo = exoPlayer
        if (exo == null) {
            playArchive(item, offset)
            return
        }
        val node = container.account.currentNodeClient ?: return
        val id = item.nodeRecordingId ?: return
        val index = (0 until exo.mediaItemCount).firstOrNull { exo.getMediaItemAt(it).mediaId == id }
        val ended = exo.playbackState == Player.STATE_ENDED
        if (index == null) {
            exo.setMediaItem(node.media(id), offset)
            exo.prepare()
        } else {
            exo.seekTo(index, offset)
        }
        if (ended) exo.play()
        _state.update { it.copy(positionMs = offset, phase = PlayPhase.Streaming, nextStartMs = null) }
    }

    fun playNextArchive(): Boolean {
        val next = findNextArchiveItem() ?: return false
        seekArchive(next, 0L)
        return true
    }

    fun returnToLive() {
        if (desiredArchive == null && _state.value.phase is PlayPhase.Streaming) return
        this.desiredArchive = null
        this.desiredInitialSeekMs = 0L
        this.isForegroundPaused = false
        restartStream()
    }

    fun setQuality(quality: StreamQuality) {
        container.settings.setQuality(quality)
        val node = container.account.currentNodeClient
        val ws = activeWebSocket
        if (node != null && desiredArchive == null && ws != null) {
            if (quality == StreamQuality.SD && _state.value.qualityLocked) {
                _state.update {
                    it.copy(infoMessage = "Сервер сейчас ведёт запись в HD — переключение на SD временно недоступно")
                }
                return
            }
            desiredQuality = quality
            _state.update {
                it.copy(
                    quality = quality,
                    infoMessage = "Переключение на ${quality.name}…",
                )
            }
            if (!node.sendLiveQuality(ws, quality)) {
                restartStream()
            }
            return
        }
        if (quality == desiredQuality && desiredArchive == null && _state.value.phase is PlayPhase.Streaming) return
        desiredQuality = quality
        desiredArchive = null
        restartStream()
    }

    fun clearInfoMessage() {
        _state.update { it.copy(infoMessage = null) }
    }

    fun retry() {
        isForegroundPaused = false
        restartStream()
    }

    fun toggleAudio() {
        audio.isMuted = !audio.isMuted
        val muted = audio.isMuted
        exoPlayer?.let { exo ->
            mainHandler.post { exo.volume = if (muted) 0f else 1f }
        }
        _state.update { it.copy(audioOn = !muted) }
    }

    fun togglePlayPause() {
        val exo = exoPlayer ?: return
        mainHandler.post {
            if (exo.playWhenReady && exo.playbackState != Player.STATE_ENDED) {
                exo.pause()
                _state.update { it.copy(isMediaPaused = true) }
            } else {
                if (exo.playbackState == Player.STATE_ENDED) {
                    exo.seekTo(0L)
                }
                exo.play()
                _state.update { it.copy(isMediaPaused = false, phase = PlayPhase.Streaming) }
            }
        }
    }

    fun cyclePlaybackSpeed() {
        val enableAuto = !automaticSpeed && currentSpeed == 4f &&
            archivePlaylist.any { it.triggerKind == "continuous_sd" }
        currentSpeed = when {
            automaticSpeed -> 1f
            enableAuto -> desiredArchive?.reviewSpeed() ?: 1f
            currentSpeed == 1f -> 2f
            currentSpeed == 2f -> 4f
            else -> 1f
        }
        automaticSpeed = enableAuto
        exoPlayer?.setPlaybackSpeed(currentSpeed)
        _state.update { it.copy(playbackSpeed = currentSpeed, automaticSpeed = automaticSpeed) }
    }

    fun seekTo(positionMs: Long) {
        val exo = exoPlayer ?: return
        val clamped = positionMs.coerceAtLeast(0L)
        _state.update { it.copy(positionMs = clamped) }
        mainHandler.post { exo.seekTo(clamped) }
    }

    fun updateCurrentPinned(pinned: Boolean) {
        desiredArchive = desiredArchive?.copy(pinned = pinned)
        val currentId = desiredArchive?.nodeRecordingId
        if (currentId != null) {
            archivePlaylist = archivePlaylist.map {
                if (it.nodeRecordingId == currentId) it.copy(pinned = pinned) else it
            }
        }
        _state.update { it.copy(isCurrentPinned = pinned) }
    }

    fun ptz(direction: PtzDirection, pressed: Boolean) {
        _state.update { it.copy(ptzActive = if (pressed) direction else null) }
        ptzChannel.trySend(PtzCommand(direction, pressed))
    }

    fun onBackground() {
        if (isForegroundPaused) return
        exoPlayer?.let {
            desiredInitialSeekMs = it.currentPosition
            resumePaused = !it.playWhenReady
        }
        isForegroundPaused = true
        scope.launch {
            lifecycleMutex.withLock {
                stopStreamLocked()
                _state.update { it.copy(phase = PlayPhase.Paused, fps = 0, kbps = 0) }
            }
        }
    }

    fun onForeground() {
        if (!isForegroundPaused || serial == null) return
        isForegroundPaused = false
        restartStream()
    }

    fun release() {
        ptzChannel.close()
        // ViewModelScope is already cancelled when onCleared runs.
        CoroutineScope(Dispatchers.Main.immediate).launch {
            lifecycleMutex.withLock {
                stopStreamLocked()
                decoder.release()
                _state.value = PlaybackState()
            }
        }
    }

    private fun findNextArchiveItem(): ArchiveItem? {
        val currentId = desiredArchive?.nodeRecordingId ?: return null
        val idx = archivePlaylist.indexOfFirst { it.nodeRecordingId == currentId }
        if (idx < 0 || idx + 1 >= archivePlaylist.size) return null
        return archivePlaylist[idx + 1]
    }

    private fun restartStream() {
        val targetSerial = serial ?: return
        val quality = desiredQuality
        val archive = desiredArchive
        val initialSeek = desiredInitialSeekMs
        val node = container.account.currentNodeClient
        scope.launch {
            lifecycleMutex.withLock {
                stopStreamLocked()
                val isNodeMp4 = node != null && archive?.nodeRecordingId != null
                if (!isNodeMp4) {
                    decoder.resetForNewStream()
                    currentSurface?.let { decoder.attach(it) }
                } else {
                    decoder.detach()
                }
                val cachedAspect = _state.value.videoAspect
                    ?: container.settings.cameraVideoAspect(targetSerial)
                _state.value = PlaybackState(
                    phase = PlayPhase.Connecting(if (archive != null) "Загрузка записи" else "Подключение"),
                    quality = quality,
                    videoAspect = cachedAspect,
                    isDualLensVertical = isDualLensVerticalAspect(cachedAspect),
                    audioOn = !audio.isMuted,
                    recording = archive?.entry,
                    nodeRecordingId = archive?.nodeRecordingId,
                    clipStartMs = archive?.startEpochMs ?: 0L,
                    positionMs = initialSeek,
                    isCurrentPinned = archive?.pinned ?: false,
                    isSeekable = isNodeMp4,
                    durationMs = (archive?.entry?.durationSeconds ?: 0) * 1000L,
                    playbackSpeed = currentSpeed,
                    hasNextArchive = isNodeMp4 && findNextArchiveItem() != null,
                )
                streamJob = scope.launch(Dispatchers.IO) {
                    when {
                        node != null && archive?.nodeRecordingId != null ->
                            runNodeMp4Playback(node, archive.nodeRecordingId, initialSeek)
                        node != null ->
                            runNodeLiveLoop(node, targetSerial)
                        else ->
                            runDirectSessionLoop(targetSerial, quality, archive?.entry)
                    }
                }
            }
        }
    }

    private suspend fun stopStreamLocked() {
        tickerJob?.cancel()
        tickerJob = null
        activeWebSocket?.cancel()
        activeWebSocket = null
        activeConnection?.close()
        activeConnection = null
        streamJob?.cancelAndJoin()
        releaseExoPlayer()
        streamJob = null
        audio.stop()
    }

    @OptIn(UnstableApi::class)
    private suspend fun runNodeMp4Playback(
        node: NodeClient,
        recordingId: String,
        initialSeekMs: Long,
    ) {
        val finished = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            val dataSourceFactory = OkHttpDataSource.Factory(node.http)
            val player = ExoPlayer.Builder(context)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .build()
            exoPlayer = player
            player.volume = if (audio.isMuted) 0f else 1f
            player.setPlaybackSpeed(currentSpeed)
            currentSurface?.let { player.setVideoSurface(it) }

            player.addListener(
                object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (player !== exoPlayer || mediaItem == null) return
                        val item = archivePlaylist.find { it.nodeRecordingId == mediaItem.mediaId } ?: return
                        desiredArchive = item
                        if (automaticSpeed) {
                            currentSpeed = item.reviewSpeed()
                            player.setPlaybackSpeed(currentSpeed)
                        }
                        desiredInitialSeekMs = player.currentPosition
                        _state.update {
                            it.copy(
                                recording = item.entry,
                                nodeRecordingId = item.nodeRecordingId,
                                clipStartMs = item.startEpochMs,
                                playbackSpeed = currentSpeed,
                                automaticSpeed = automaticSpeed,
                                durationMs = item.entry.durationSeconds * 1000L,
                                positionMs = player.currentPosition,
                                isCurrentPinned = item.pinned,
                                hasNextArchive = findNextArchiveItem() != null,
                                nextStartMs = null,
                            )
                        }
                        queueNext(player, node)
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (videoSize.width > 0 && videoSize.height > 0) {
                            val aspect = videoSize.width.toFloat() / videoSize.height.toFloat()
                            serial?.let { container.settings.setCameraVideoAspect(it, aspect) }
                            _state.update {
                                it.copy(
                                    resolution = "${videoSize.width}×${videoSize.height}",
                                    videoAspect = aspect,
                                    isDualLensVertical = isDualLensVerticalAspect(aspect),
                                )
                            }
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_READY -> {
                                val dur = player.duration.takeIf { it > 0L } ?: _state.value.durationMs
                                _state.update {
                                    it.copy(
                                        phase = PlayPhase.Streaming,
                                        durationMs = dur,
                                        isMediaPaused = !player.isPlaying,
                                    )
                                }
                            }
                            Player.STATE_ENDED -> {
                                _state.update {
                                    it.copy(
                                        phase = PlayPhase.PlaybackFinished,
                                        isMediaPaused = true,
                                        positionMs = it.durationMs,
                                        nextStartMs = findNextArchiveItem()?.startEpochMs,
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val cause = error.cause ?: error
                        _state.update {
                            it.copy(
                                phase = PlayPhase.Failed(
                                    AppError(
                                        title = "Не удалось воспроизвести запись",
                                        detail = cause.message ?: "Ошибка загрузки видео с сервера Iris Node.",
                                        technical = error.errorCodeName,
                                    ),
                                ),
                            )
                        }
                        finished.complete(Unit)
                    }
                },
            )
            player.setMediaItem(node.media(recordingId), initialSeekMs)
            player.prepare()
            player.playWhenReady = !resumePaused
            resumePaused = false
        }

        // Track ExoPlayer playback position smoothly.
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val player = exoPlayer ?: break
                val pos = player.currentPosition.coerceAtLeast(0L)
                val dur = player.duration.takeIf { it > 0L }
                _state.update { current ->
                    current.copy(
                        positionMs = pos,
                        durationMs = dur ?: current.durationMs,
                        isMediaPaused = !player.playWhenReady || player.playbackState == Player.STATE_ENDED,
                    )
                }
                delay(250L)
            }
        }

        finished.await()
    }

    private suspend fun releaseExoPlayer() {
        val existing = exoPlayer ?: return
        exoPlayer = null
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                existing.setVideoSurface(null)
                existing.release()
            }
        }
    }

    private suspend fun runNodeLiveLoop(node: NodeClient, targetSerial: String) {
        var attempt = 0
        while (scope.isActive && !isForegroundPaused) {
            attempt++
            _state.update { current ->
                if (current.phase is PlayPhase.Streaming) current
                else current.copy(phase = PlayPhase.Connecting("Подключение к серверу"))
            }

            frameCounter.set(0)
            byteCounter.set(0)
            audio.start()
            startTelemetryTicker()

            val done = CompletableDeferred<Throwable?>()
            val ws = node.openLiveWebSocket(
                serial = targetSerial,
                quality = desiredQuality,
                onVideoUnit = { unit ->
                    byteCounter.addAndGet(unit.size.toLong())
                    decoder.submit(unit)
                    frameCounter.incrementAndGet()
                },
                onAudioFrame = { alaw -> audio.enqueueAlaw(alaw) },
                onMeta = { meta ->
                    val actualQ = if (meta.quality.equals("SD", ignoreCase = true)) {
                        StreamQuality.SD
                    } else {
                        StreamQuality.HD
                    }
                    _state.update { current ->
                        current.copy(
                            quality = actualQ,
                            qualityLocked = meta.qualityLocked,
                            infoMessage = if (current.infoMessage?.startsWith("Переключение") == true) {
                                null
                            } else {
                                current.infoMessage
                            },
                        )
                    }
                },
                onFirstFrame = {
                    container.cameraStatus.markOnline(targetSerial)
                    _state.update { current ->
                        if (current.phase is PlayPhase.Streaming) current
                        else current.copy(phase = PlayPhase.Connecting("Декодирование кадра"))
                    }
                },
                onFailure = { err -> done.complete(err) },
            )
            activeWebSocket = ws

            val err = try {
                done.await()
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                tickerJob?.cancel()
                tickerJob = null
                audio.stop()
                runCatching { ws.cancel() }
                if (activeWebSocket === ws) activeWebSocket = null
            }

            if (!scope.isActive || isForegroundPaused) return
            val appError = err?.toAppError() ?: AppError(
                title = "Поток прервался",
                detail = "Сервер Iris Node закрыл видеопоток. Попробуйте подключиться снова.",
            )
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

    private suspend fun runDirectSessionLoop(
        targetSerial: String,
        quality: StreamQuality,
        recording: RecordingEntry?,
    ) {
        var attempt = 0
        while (scope.isActive && !isForegroundPaused) {
            attempt++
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

package com.makriq.iris.protocol

import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.ams.ServiceCode
import com.makriq.iris.protocol.media.XStreamDemuxer
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.RecordingEntry
import com.makriq.iris.protocol.rps.RpsSession
import com.makriq.iris.protocol.rps.StreamQuality
import com.makriq.iris.protocol.status.AgentClient
import com.makriq.iris.protocol.status.DeviceStatus
import com.makriq.iris.protocol.status.StatusClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

enum class StreamEndReason {
    CANCELLED,
    END_OF_RECORDING,
    DISCONNECTED,
}

/**
 * Coroutine-native camera connection managing the two-channel 6611 live stream,
 * periodic KeepAlive + control drain (so PTZ & archive queries stay alive),
 * and single-channel SD card playback.
 */
class CameraConnection(
    val device: CameraDevice,
    private val status: StatusClient,
    private val agent: AgentClient,
    private val clientToken: String,
    private val onStage: (String) -> Unit = {},
) {
    private val authCode: String = device.code(ServiceCode.RPS)
        ?: throw IrisProtocolException(IrisProtocolException.Stage.LOGIN, "camera_without_rps_code")

    @Volatile
    private var controlSession: RpsSession? = null

    @Volatile
    private var mediaSession: RpsSession? = null

    @Volatile
    private var stopped = false

    suspend fun runLive(
        quality: StreamQuality,
        onVideoUnit: (ByteArray) -> Unit,
        onAudioFrame: (ByteArray) -> Unit,
        onFirstFrame: () -> Unit,
    ): StreamEndReason = withContext(Dispatchers.IO) {
        stopped = false
        onStage("Поиск камеры")
        val route = status.status(device.serial, authCode)
        onStage("Камера в сети")

        val control = openSession(route, AgentClient.SERVICE_CONTROL, AgentClient.STEP_CONTROL)
        controlSession = control
        val mount = control.open()

        val media = openSession(route, AgentClient.SERVICE_MEDIA, AgentClient.STEP_MEDIA)
        mediaSession = media
        media.connectPlain()
        // Send initial plain claim without blocking for 6s before control startLive;
        // then start live on control, then confirm on media channel.
        media.sendPlainClaimStart(mount.sessionId, quality)
        control.startLive(quality)
        media.startPlainMedia(mount.sessionId, quality, timeoutMs = 4_500)
        onStage("Ожидание первого кадра")

        val demuxer = XStreamDemuxer().apply { setMediaKey(mount.vekey1) }
        var firstFrameSeen = false

        try {
            coroutineScope {
                // Keep both control and media channels alive and drain control responses.
                val keepAliveJob = launch(Dispatchers.IO) {
                    var lastKeepAliveAt = System.currentTimeMillis()
                    while (isActive && !stopped) {
                        val now = System.currentTimeMillis()
                        if (now - lastKeepAliveAt >= KEEPALIVE_INTERVAL_MS) {
                            runCatching { control.sendKeepAlive() }
                            runCatching { media.sendPlainKeepAlive(mount.sessionId) }
                            lastKeepAliveAt = now
                        }
                        runCatching { control.pollControlFrame(timeoutMs = 500) }
                        delay(250)
                    }
                }

                val stopReason = media.pump(
                    running = { isActive && !stopped },
                    onData = { payload ->
                        demuxer.push(
                            payload = payload,
                            onVideoUnit = { unit ->
                                if (!firstFrameSeen) {
                                    firstFrameSeen = true
                                    onFirstFrame()
                                }
                                onVideoUnit(unit)
                            },
                            onAudioFrame = onAudioFrame,
                        )
                    },
                    idleTimeoutMs = 18_000,
                )
                keepAliveJob.cancel()
                when (stopReason) {
                    RpsSession.PumpStopReason.CANCELLED -> StreamEndReason.CANCELLED
                    RpsSession.PumpStopReason.EOF,
                    RpsSession.PumpStopReason.IDLE_TIMEOUT,
                    -> StreamEndReason.DISCONNECTED
                }
            }
        } finally {
            withContext(NonCancellable) { close() }
        }
    }

    suspend fun runPlayback(
        recording: RecordingEntry,
        onVideoUnit: (ByteArray) -> Unit,
        onAudioFrame: (ByteArray) -> Unit,
        onFirstFrame: () -> Unit,
    ): StreamEndReason = withContext(Dispatchers.IO) {
        stopped = false
        onStage("Поиск камеры")
        val route = status.status(device.serial, authCode)
        val session = openSession(route, AgentClient.SERVICE_CONTROL, AgentClient.STEP_CONTROL)
        controlSession = session
        val mount = session.open()
        session.startPlayback(recording)

        val demuxer = XStreamDemuxer().apply { setMediaKey(mount.vekey1) }
        var firstFrameSeen = false

        try {
            val stopReason = session.pump(
                running = { isActive && !stopped },
                onData = { payload ->
                    demuxer.push(
                        payload = payload,
                        onVideoUnit = { unit ->
                            if (!firstFrameSeen) {
                                firstFrameSeen = true
                                onFirstFrame()
                            }
                            onVideoUnit(unit)
                        },
                        onAudioFrame = onAudioFrame,
                    )
                },
                idleTimeoutMs = 10_000,
            )
            when {
                stopReason == RpsSession.PumpStopReason.CANCELLED -> StreamEndReason.CANCELLED
                firstFrameSeen -> StreamEndReason.END_OF_RECORDING
                else -> StreamEndReason.DISCONNECTED
            }
        } finally {
            withContext(NonCancellable) { close() }
        }
    }

    /** Sends PTZ command on the active control session (thread-safe). */
    fun ptz(direction: PtzDirection, step: Int, start: Boolean) {
        val active = controlSession ?: return
        if (active.isClosed || active.mount == null) return
        active.ptz(direction, step, start)
    }

    /**
     * Queries SD card recordings, reusing the active control session when mounted
     * to avoid opening a competing second login against the camera.
     */
    suspend fun queryRecordings(from: LocalDateTime, to: LocalDateTime): List<RecordingEntry> =
        withContext(Dispatchers.IO) {
            val format = AlarmClient.TIME_FORMAT
            val startStr = format.format(from)
            val endStr = format.format(to)
            val active = controlSession
            if (active != null && !active.isClosed && active.mount != null) {
                return@withContext active.queryRecordings(startStr, endStr)
                    .sortedByDescending { it.startTime }
            }
            val route = status.status(device.serial, authCode)
            val temp = openSession(route, AgentClient.SERVICE_CONTROL, AgentClient.STEP_CONTROL)
            temp.use {
                it.open()
                it.queryRecordings(startStr, endStr).sortedByDescending { row -> row.startTime }
            }
        }

    fun close() {
        stopped = true
        runCatching { mediaSession?.close() }
        runCatching { controlSession?.close() }
        mediaSession = null
        controlSession = null
    }

    private suspend fun openSession(
        route: DeviceStatus,
        serviceType: String,
        step: String,
    ): RpsSession {
        val sessionToken = randomAgentToken(32)
        val relay = agent.selectRelay(
            status = route,
            serial = device.serial,
            authCode = authCode,
            clientToken = clientToken,
            sessionToken = sessionToken,
            serviceType = serviceType,
            step = step,
        )
        return RpsSession(
            relay = relay,
            cloudId = device.serial,
            authCode = authCode,
            adminToken = device.adminToken,
            clientToken = clientToken,
            sessionToken = sessionToken,
            onStage = onStage,
        )
    }

    private companion object {
        const val KEEPALIVE_INTERVAL_MS = 14_000L
    }
}

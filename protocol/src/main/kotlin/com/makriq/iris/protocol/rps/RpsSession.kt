package com.makriq.iris.protocol.rps

import com.makriq.iris.protocol.IrisJson
import com.makriq.iris.protocol.IrisProtocolException
import com.makriq.iris.protocol.IrisProtocolException.Stage
import com.makriq.iris.protocol.buildClientToken
import com.makriq.iris.protocol.crypto.AmsCrypto
import com.makriq.iris.protocol.randomAgentToken
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe 6611 TCP session to an iCSee camera through a relay.
 *
 * All outbound XOR encryption + socket writes happen atomically under [writeLock],
 * preventing stream-cipher desynchronization when PTZ / keepalive / control commands
 * overlap.
 */
class RpsSession(
    private val relay: RelayEndpoint,
    private val cloudId: String,
    private val authCode: String,
    private val adminToken: String,
    val clientToken: String = buildClientToken(),
    val sessionToken: String = randomAgentToken(32),
    private val onStage: (String) -> Unit = {},
) : Closeable {

    private var socket: Socket? = null
    private var reader: RpsFrameReader? = null
    private var output: OutputStream? = null
    private var txCipher: XorKeystream? = null
    private val writeLock = Any()
    private val readLock = Any()
    private val msgIdGen = AtomicLong(Rps.MEDIA_MSG_ID)
    private val pendingData = ArrayDeque<ByteArray>()

    @Volatile
    var mount: MountInfo? = null
        private set

    @Volatile
    var isClosed: Boolean = false
        private set

    fun open(timeoutMs: Int = 18_000): MountInfo {
        try {
            val frameReader = connectAndHandshake(timeoutMs)
            val claimJson = claim(frameReader, timeoutMs)
            val loginInfo = Payloads.login(claimJson, cloudId, adminToken)
            val mountInfo = login(frameReader, loginInfo, claimJson, timeoutMs)
            mount = mountInfo
            return mountInfo
        } catch (error: Throwable) {
            closeQuietly()
            if (error is IrisProtocolException) throw error
            throw IrisProtocolException(Stage.TRANSPORT, error.javaClass.simpleName, error)
        }
    }

    fun connectPlain(timeoutMs: Int = 15_000) {
        try {
            connectAndHandshake(timeoutMs)
        } catch (error: Throwable) {
            closeQuietly()
            if (error is IrisProtocolException) throw error
            throw IrisProtocolException(Stage.TRANSPORT, error.javaClass.simpleName, error)
        }
    }

    private fun connectAndHandshake(timeoutMs: Int): RpsFrameReader {
        val sock = Socket()
        socket = sock
        sock.tcpNoDelay = true
        sock.soTimeout = timeoutMs
        onStage("Подключение к релею")
        sock.connect(InetSocketAddress(relay.host, relay.port), timeoutMs)
        output = sock.getOutputStream()

        sendHandshake()
        val ack = HandshakeReader(sock).read(timeoutMs)
        val ackJson = runCatching { IrisJson.parseToJsonElement(ack.json).jsonObject }.getOrNull()
            ?: throw IrisProtocolException(Stage.HANDSHAKE, "acknowledgement_not_json")
        val errorNum = ackJson["ErrorNum"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
        if (errorNum != 200 && errorNum != 0) {
            throw IrisProtocolException(Stage.HANDSHAKE, "rejected:$errorNum")
        }

        val frameReader = RpsFrameReader(sock, relay.randomStr.ifBlank { null }, ack.leftover)
        reader = frameReader
        synchronized(writeLock) {
            txCipher = relay.randomStr.takeIf { it.isNotEmpty() }?.let { XorKeystream(it) }
        }
        return frameReader
    }

    /** Sends the plain Claim+Start frame on the media channel without blocking for long timeouts. */
    fun sendPlainClaimStart(runtimeSessionId: Long, quality: StreamQuality) {
        val payload = Payloads.plainClaimStart(quality, Rps.sessionHex(runtimeSessionId))
        send(
            RpsFrameCodec.build(
                msgType = 0,
                sessionId = runtimeSessionId,
                msgId = PLAIN_CLAIM_MSG_ID,
                unk = 0,
                cmd = Rps.CLAIM_CMD,
                payload = withNul(payload),
            ),
        )
    }

    /** Sends plain Claim+Start and waits briefly for confirmation or first data frame. */
    fun startPlainMedia(
        runtimeSessionId: Long,
        quality: StreamQuality,
        timeoutMs: Int = 4_000,
    ): Boolean {
        sendPlainClaimStart(runtimeSessionId, quality)
        onStage("Открытие видеоканала")
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline && !isClosed) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000L).toInt().coerceAtLeast(100)
            val frame = try {
                requireReader().nextFrame(remaining)
            } catch (_: SocketTimeoutException) {
                return false
            }
            when (frame.cmd) {
                Rps.DATA_CMD -> {
                    pendingData.addLast(frame.payload)
                    return true
                }

                Rps.CLAIM_RESPONSE_CMD, Rps.MEDIA_RESPONSE_CMD -> {
                    val json = runCatching { decodePayload(frame, null) }
                        .getOrDefault(JsonObject(emptyMap()))
                    val ret = json["Ret"]?.jsonPrimitive?.content?.toIntOrNull()
                    if (ret != null && ret != 100 && ret != 103 && ret != 101) {
                        throw IrisProtocolException(Stage.MEDIA, "plain_channel_ret:$ret")
                    }
                    if (ret == 100) return true
                }
            }
        }
        return false
    }

    suspend fun startLive(quality: StreamQuality, timeoutMs: Int = 6_000) {
        val info = requireMount()
        onStage("Согласование потока")
        warmUp(info)

        sendControl(
            cmd = Rps.MEDIA_CMD,
            msgId = Rps.MEDIA_MSG_ID,
            unk = 0,
            plainText = Payloads.opMonitorStart(quality, info.sessionHex, info.vekey1),
            sessionId = info.sessionId,
        )

        var lastRet = -1
        var nudges = 0
        val deadline = System.nanoTime() + MEDIA_START_WINDOW_MS * 1_000_000L
        while (System.nanoTime() < deadline && !isClosed) {
            val response = try {
                readUntil(requireReader(), Rps.MEDIA_RESPONSE_CMD, minOf(timeoutMs, 2_500))
            } catch (_: IrisProtocolException) {
                if (lastRet == MEDIA_READYING || lastRet == MEDIA_PENDING) return
                throw IrisProtocolException(Stage.MEDIA, "media_timeout")
            }
            val json = decodePayload(response, info.communicateKey)
            lastRet = json["Ret"]?.jsonPrimitive?.content?.toIntOrNull() ?: -1
            if (lastRet == MEDIA_STARTED) return
            if (lastRet == MEDIA_REJECTED) {
                throw IrisProtocolException(Stage.MEDIA, "media_ret:$lastRet")
            }
            if (nudges == 0) {
                delay(MEDIA_READY_DELAY)
                sendPostStartNudges(info)
            }
            sendControl(
                cmd = Rps.MEDIA_CMD,
                msgId = Rps.MEDIA_MSG_ID + 216 + nudges * 8,
                unk = 0,
                plainText = Payloads.opMonitorStartChannelOnly(randomAgentToken(32)),
                sessionId = info.sessionId,
            )
            nudges++
        }
        if (lastRet == MEDIA_READYING || lastRet == MEDIA_PENDING) return
        throw IrisProtocolException(Stage.MEDIA, "media_ret:$lastRet")
    }

    /** Sends an encrypted KeepAlive frame on a mounted control session. */
    fun sendKeepAlive() {
        val info = mount ?: return
        if (isClosed) return
        sendControl(
            cmd = Rps.KEEPALIVE_CMD,
            msgId = nextMsgId(),
            unk = 0,
            plainText = Payloads.namedSession("KeepAlive", info.sessionHex),
            sessionId = info.sessionId,
            encrypt = true,
        )
    }

    /** Sends a plain KeepAlive frame on the second (media) 6611 channel. */
    fun sendPlainKeepAlive(runtimeSessionId: Long) {
        if (isClosed) return
        val payload = Payloads.namedSession("KeepAlive", Rps.sessionHex(runtimeSessionId))
        send(
            RpsFrameCodec.build(
                msgType = 0,
                sessionId = runtimeSessionId,
                msgId = nextMsgId(),
                unk = 0,
                cmd = Rps.KEEPALIVE_CMD,
                payload = withNul(payload),
            ),
        )
    }

    /** Drains one frame from the control socket (with short timeout) so responses don't pile up. */
    fun pollControlFrame(timeoutMs: Int = 500): RpsFrame? = synchronized(readLock) {
        if (isClosed) return@synchronized null
        val r = reader ?: return@synchronized null
        try {
            r.nextFrame(timeoutMs)
        } catch (_: SocketTimeoutException) {
            null
        }
    }

    enum class PumpStopReason { CANCELLED, EOF, IDLE_TIMEOUT }

    fun pump(
        running: () -> Boolean,
        onData: (ByteArray) -> Unit,
        onControl: (Int, JsonObject) -> Unit = { _, _ -> },
        idleTimeoutMs: Long = 20_000,
    ): PumpStopReason {
        val communicateKey = mount?.communicateKey.orEmpty()
        var lastFrameAt = System.currentTimeMillis()
        while (pendingData.isNotEmpty()) {
            onData(pendingData.removeFirst())
            lastFrameAt = System.currentTimeMillis()
            if (!running() || isClosed) return PumpStopReason.CANCELLED
        }
        while (running() && !isClosed) {
            val frame = try {
                requireReader().nextFrame(1_000)
            } catch (_: SocketTimeoutException) {
                if (System.currentTimeMillis() - lastFrameAt > idleTimeoutMs) {
                    return PumpStopReason.IDLE_TIMEOUT
                }
                continue
            } catch (_: EOFException) {
                return if (isClosed || !running()) PumpStopReason.CANCELLED else PumpStopReason.EOF
            } catch (err: java.io.IOException) {
                if (isClosed || !running()) return PumpStopReason.CANCELLED
                throw err
            }
            lastFrameAt = System.currentTimeMillis()
            when (frame.cmd) {
                Rps.DATA_CMD -> if (frame.payload.isNotEmpty()) onData(frame.payload)
                Rps.CLAIM_RESPONSE_CMD, Rps.LOGIN_RESPONSE_CMD, Rps.KEEPALIVE_RESPONSE_CMD -> Unit
                else -> {
                    val json = runCatching { decodePayload(frame, communicateKey) }
                        .getOrDefault(JsonObject(emptyMap()))
                    if (json.isNotEmpty()) onControl(frame.cmd, json)
                }
            }
        }
        return PumpStopReason.CANCELLED
    }

    fun ptz(direction: PtzDirection, step: Int, start: Boolean) {
        val info = requireMount()
        val preset = if (start) 65535 else -1
        val payload = Payloads.ptz(direction, info.sessionId, step.coerceIn(1, 8), preset)
        sendControl(
            cmd = Rps.PTZ_CMD,
            msgId = nextMsgId(),
            unk = 0,
            plainText = payload,
            sessionId = info.sessionId,
        )
    }

    fun queryRecordings(beginTime: String, endTime: String, timeoutMs: Int = 12_000): List<RecordingEntry> =
        synchronized(readLock) {
            val info = requireMount()
            sendControl(
                cmd = Rps.FILE_QUERY_CMD,
                msgId = nextMsgId(),
                unk = 0,
                plainText = Payloads.fileQuery(beginTime, endTime),
                sessionId = info.sessionId,
            )
            val response = readUntil(requireReader(), Rps.FILE_QUERY_RESPONSE_CMD, timeoutMs)
            val json = decodePayload(response, info.communicateKey)
            val rows = runCatching { json["OPFileQuery"]!!.jsonArray }.getOrNull() ?: return emptyList()
            rows.mapNotNull { element ->
                val row = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
                val start = row["BeginTime"]?.jsonPrimitive?.content.orEmpty()
                val end = row["EndTime"]?.jsonPrimitive?.content.orEmpty()
                if (start.isBlank()) return@mapNotNull null
                RecordingEntry(
                    fileName = row["FileName"]?.jsonPrimitive?.content.orEmpty(),
                    startTime = start,
                    endTime = end,
                    durationSeconds = row["Duration"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                    channel = row["Channel"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                    fileLength = row["FileLength"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
                )
            }
        }

    fun startPlayback(recording: RecordingEntry) {
        val info = requireMount()
        val endTime = recording.endTime.ifBlank { recording.startTime }
        sendControl(
            cmd = Rps.PLAYBACK_CLAIM_CMD,
            msgId = 0x50,
            unk = 0,
            plainText = Payloads.playback(
                action = "Claim",
                recording = recording,
                startTime = recording.startTime,
                endTime = endTime,
                sessionIdText = info.sessionHex,
                vekey1 = info.vekey1,
            ),
            sessionId = info.sessionId,
            encrypt = false,
        )
        onStage("Подготовка записи")
        runCatching { readUntil(requireReader(), Rps.PLAYBACK_RESPONSE_CMD, 2_000) }

        sendControl(
            cmd = Rps.PLAYBACK_CONTROL_CMD,
            msgId = 0x58,
            unk = 0,
            plainText = Payloads.playback(
                action = "SetIntelligentType",
                recording = recording,
                startTime = recording.startTime,
                endTime = endTime,
                sessionIdText = info.sessionHex,
            ),
            sessionId = info.sessionId,
            encrypt = false,
        )
        runCatching { readUntil(requireReader(), Rps.PLAYBACK_RESPONSE_CMD, 2_000) }

        sendControl(
            cmd = Rps.PLAYBACK_CONTROL_CMD,
            msgId = 0x60,
            unk = 0,
            plainText = Payloads.playback(
                action = "Start",
                recording = recording,
                startTime = recording.startTime,
                endTime = endTime,
                sessionIdText = info.sessionHex,
                vekey1 = info.vekey1,
            ),
            sessionId = info.sessionId,
            encrypt = false,
        )
        onStage("Загрузка кадров архива")
    }

    private fun sendHandshake() {
        val payload = "$authCode:$clientToken:$cloudId:$sessionToken"
        val wire = Base64.getEncoder().encodeToString(payload.toByteArray(Charsets.UTF_8)) + "XXEE"
        val stream = output ?: throw IrisProtocolException(Stage.TRANSPORT, "not_connected")
        synchronized(writeLock) {
            stream.write(wire.toByteArray(Charsets.US_ASCII))
            stream.flush()
        }
        onStage("Рукопожатие с релеем")
    }

    private fun claim(frameReader: RpsFrameReader, timeoutMs: Int): JsonObject {
        val payload = Payloads.claim(
            claimRandomA = randomAgentToken(4),
            sessionHex = Rps.sessionHex(Rps.CLAIM_SESSION_ID),
            quality = StreamQuality.HD,
        )
        send(
            RpsFrameCodec.build(
                msgType = 0,
                sessionId = Rps.CLAIM_SESSION_ID,
                msgId = Rps.CLAIM_MSG_ID,
                unk = Rps.LOGIN_UNK,
                cmd = Rps.CLAIM_CMD,
                payload = withNul(payload),
            ),
        )
        onStage("Запрос параметров камеры")
        val response = readUntil(frameReader, Rps.CLAIM_RESPONSE_CMD, timeoutMs)
        return decodePayload(response, communicateKey = null)
    }

    private fun login(
        frameReader: RpsFrameReader,
        loginInfo: LoginFrame,
        claimJson: JsonObject,
        timeoutMs: Int,
    ): MountInfo {
        send(
            RpsFrameCodec.build(
                msgType = 0,
                sessionId = 0,
                msgId = Rps.LOGIN_MSG_ID,
                unk = Rps.LOGIN_UNK,
                cmd = Rps.LOGIN_CMD,
                payload = withNul(loginInfo.text),
            ),
        )
        onStage("Авторизация на камере")
        val response = readUntil(frameReader, Rps.LOGIN_RESPONSE_CMD, timeoutMs)
        val json = decodePayload(response, communicateKey = null)
        val ret = json["Ret"]?.jsonPrimitive?.content?.toIntOrNull() ?: -1
        if (ret != 100) {
            throw IrisProtocolException(Stage.DEVICE_LOGIN, "camera_login_ret:$ret")
        }
        val sessionText = json["SessionID"]?.jsonPrimitive?.content.orEmpty()
        val sessionId = sessionText.toLongOrNull()
            ?: sessionText.removePrefix("0x").takeIf { it.isNotEmpty() }?.toLongOrNull(16)
            ?: response.sessionId
        val communicateKey = loginInfo.communicateKey
            .ifBlank { json["CommunicateKey"]?.jsonPrimitive?.content.orEmpty() }
        if (communicateKey.isEmpty()) {
            throw IrisProtocolException(Stage.DEVICE_LOGIN, "missing_communicate_key")
        }
        msgIdGen.set(Rps.MEDIA_MSG_ID)
        return MountInfo(
            sessionId = sessionId,
            sessionHex = Rps.sessionHex(sessionId),
            communicateKey = communicateKey,
            claim = claimJson,
            vekey1 = loginInfo.vekey1,
        )
    }

    private suspend fun warmUp(info: MountInfo) {
        val probes = listOf(
            "fVideo.AudioSupportType" to 64L,
            "Detect.MotionDetect.[0]" to 72L,
            "Uart.PTZControlCmd" to 88L,
            "Ptz.GunBallLocate" to 96L,
        )
        for ((name, msgId) in probes) {
            val ok = runCatching {
                sendControl(
                    cmd = 0x0412,
                    msgId = msgId,
                    unk = 0,
                    plainText = Payloads.namedSession(name, info.sessionHex),
                    sessionId = info.sessionId,
                )
                readUntil(requireReader(), 0x0413, WARMUP_RESPONSE_TIMEOUT)
                true
            }.getOrDefault(false)
            if (!ok) delay(WARMUP_STEP_DELAY)
        }
        delay(WARMUP_SETTLE_DELAY)
    }

    private suspend fun sendPostStartNudges(info: MountInfo) {
        val frames = listOf(
            Triple(0x0550, 112L, Payloads.namedSessionFirst("FishEyePlatform", "0x01")),
            Triple(0x064A, 120L, Payloads.optUpData(info.sessionHex)),
            Triple(0x03FC, 128L, Payloads.namedSession("WifiRouteInfo", info.sessionHex)),
            Triple(0x0550, 136L, Payloads.namedSession("DecoderPram", info.sessionHex)),
        )
        for ((cmd, msgId, text) in frames) {
            runCatching {
                sendControl(cmd = cmd, msgId = msgId, unk = 0, plainText = text, sessionId = info.sessionId)
            }
            delay(50)
        }
    }

    private fun sendControl(
        cmd: Int,
        msgId: Long,
        unk: Int,
        plainText: String,
        sessionId: Long,
        encrypt: Boolean = true,
    ) {
        val info = requireMount()
        val body = if (encrypt) {
            AmsCrypto.encryptCbcZeroPadBase64(
                plainText.toByteArray(Charsets.UTF_8),
                info.communicateKey,
            ).toByteArray(Charsets.US_ASCII) + 0.toByte()
        } else {
            withNul(plainText)
        }
        send(
            RpsFrameCodec.build(
                msgType = 0,
                sessionId = sessionId,
                msgId = msgId,
                unk = unk,
                cmd = cmd,
                payload = body,
            ),
        )
    }

    /**
     * Atomically XOR-encrypts and writes [frame]. Keeping `txCipher.apply` inside
     * [writeLock] guarantees keystream offset matches exact wire order.
     */
    private fun send(frame: ByteArray) {
        synchronized(writeLock) {
            val stream = output ?: throw IrisProtocolException(Stage.TRANSPORT, "not_connected")
            val cipher = txCipher
            val data = if (cipher != null) frame.copyOf().also { cipher.apply(it) } else frame
            stream.write(data)
            stream.flush()
        }
    }

    private fun readUntil(frameReader: RpsFrameReader, cmd: Int, timeoutMs: Int): RpsFrame {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline && !isClosed) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000L).toInt().coerceAtLeast(50)
            val frame = try {
                frameReader.nextFrame(remaining)
            } catch (_: SocketTimeoutException) {
                break
            }
            if (frame.cmd == Rps.DATA_CMD) {
                pendingData.addLast(frame.payload)
                continue
            }
            if (frame.cmd == cmd) return frame
        }
        throw IrisProtocolException(Stage.TIMEOUT, "cmd_0x${cmd.toString(16)}")
    }

    private fun decodePayload(frame: RpsFrame, communicateKey: String?): JsonObject {
        val text = frame.payloadText()
        if (text.isBlank()) return JsonObject(emptyMap())
        if (text.trimStart().startsWith("{")) {
            return runCatching { IrisJson.parseToJsonElement(text).jsonObject }
                .getOrDefault(JsonObject(emptyMap()))
        }
        if (!communicateKey.isNullOrEmpty()) {
            val plain = AmsCrypto.decryptCbcZeroPadBase64(text, communicateKey)
            if (plain.isNotEmpty()) {
                val decoded = runCatching {
                    IrisJson.parseToJsonElement(String(plain, Charsets.UTF_8)).jsonObject
                }.getOrNull()
                if (decoded != null) return decoded
            }
        }
        val legacy = AmsCrypto.decryptCbcZeroPadBase64(text, Rps.LOGIN_TRANSPORT_KEY)
        if (legacy.isNotEmpty()) {
            return runCatching {
                IrisJson.parseToJsonElement(String(legacy, Charsets.UTF_8)).jsonObject
            }.getOrDefault(JsonObject(emptyMap()))
        }
        return JsonObject(emptyMap())
    }

    private fun nextMsgId(): Long = msgIdGen.addAndGet(0x10)

    private fun requireMount(): MountInfo =
        mount ?: throw IrisProtocolException(Stage.CLAIM, "session_not_mounted")

    private fun requireReader(): RpsFrameReader =
        reader ?: throw IrisProtocolException(Stage.TRANSPORT, "not_connected")

    private fun withNul(text: String): ByteArray = text.toByteArray(Charsets.UTF_8) + 0.toByte()

    override fun close() {
        isClosed = true
        closeQuietly()
    }

    private fun closeQuietly() {
        runCatching { socket?.close() }
        socket = null
        reader = null
        synchronized(writeLock) {
            output = null
            txCipher = null
        }
    }

    private companion object {
        const val PLAIN_CLAIM_MSG_ID = 24L
        const val MEDIA_STARTED = 100
        const val MEDIA_READYING = 101
        const val MEDIA_PENDING = 103
        const val MEDIA_REJECTED = 117
        const val MEDIA_START_WINDOW_MS = 5_000L
        const val MEDIA_READY_DELAY = 900L
        const val WARMUP_STEP_DELAY = 100L
        const val WARMUP_RESPONSE_TIMEOUT = 2_000
        const val WARMUP_SETTLE_DELAY = 150L
    }
}

package com.makriq.iris.protocol.rps

import com.makriq.iris.protocol.IrisProtocolException
import com.makriq.iris.protocol.readU16Le
import com.makriq.iris.protocol.readU32Le
import com.makriq.iris.protocol.writeU16Le
import com.makriq.iris.protocol.writeU32Le
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64

data class RelayEndpoint(
    val host: String,
    val port: Int,
    val randomStr: String = "",
)

data class RpsFrame(
    val msgType: Int,
    val sessionId: Long,
    val msgId: Long,
    val unk: Int,
    val cmd: Int,
    val payload: ByteArray,
) {
    fun payloadText(): String {
        var end = payload.size
        while (end > 0 && payload[end - 1].toInt() == 0) end--
        return String(payload, 0, end, Charsets.UTF_8)
    }
}

internal object RpsFrameCodec {
    const val MAGIC_A = 0xFF
    const val MAGIC_B = 0x01
    const val HEADER_LEN = 20
    const val MAX_PAYLOAD = 32 * 1024 * 1024

    fun build(
        msgType: Int,
        sessionId: Long,
        msgId: Long,
        unk: Int,
        cmd: Int,
        payload: ByteArray,
    ): ByteArray {
        val out = ByteArray(HEADER_LEN + payload.size)
        out[0] = MAGIC_A.toByte()
        out[1] = MAGIC_B.toByte()
        writeU16Le(msgType).copyInto(out, 2)
        writeU32Le(sessionId).copyInto(out, 4)
        writeU32Le(msgId).copyInto(out, 8)
        writeU16Le(unk).copyInto(out, 12)
        writeU16Le(cmd).copyInto(out, 14)
        writeU32Le(payload.size.toLong()).copyInto(out, 16)
        payload.copyInto(out, HEADER_LEN)
        return out
    }
}

internal class RpsFrameReader(
    private val socket: Socket,
    key: String?,
    seed: ByteArray = ByteArray(0),
) {
    private val cipher = key?.takeIf { it.isNotEmpty() }?.let { XorKeystream(it) }
    private var buffer = ByteArray(64 * 1024)
    private var start = 0
    private var end = 0

    init {
        if (seed.isNotEmpty()) {
            ensureCapacity(seed.size)
            seed.copyInto(buffer, 0)
            end = seed.size
            cipher?.apply(buffer, 0, seed.size)
        }
    }

    fun nextFrame(timeoutMs: Int): RpsFrame {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val frame = tryParse()
            if (frame != null) return frame
            val remaining = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
            if (remaining <= 0) throw SocketTimeoutException("frame timeout")
            socket.soTimeout = remaining
            if (end == buffer.size) compact()
            if (end == buffer.size) ensureCapacity(buffer.size * 2)
            val read = socket.getInputStream().read(buffer, end, buffer.size - end)
            if (read < 0) throw EOFException("relay closed the session")
            cipher?.apply(buffer, end, read)
            end += read
        }
    }

    private fun tryParse(): RpsFrame? {
        while (true) {
            if (end - start < 2) return null
            if (buffer[start] != RpsFrameCodec.MAGIC_A.toByte() ||
                buffer[start + 1] != RpsFrameCodec.MAGIC_B.toByte()
            ) {
                val next = indexOfMagic()
                if (next < 0) {
                    start = maxOf(start, end - 1)
                    return null
                }
                start = next
                continue
            }
            if (end - start < RpsFrameCodec.HEADER_LEN) return null
            val msgType = buffer.readU16Le(start + 2)
            val sessionId = buffer.readU32Le(start + 4)
            val msgId = buffer.readU32Le(start + 8)
            val unk = buffer.readU16Le(start + 12)
            val cmd = buffer.readU16Le(start + 14)
            val payloadLen = buffer.readU32Le(start + 16)
            if (payloadLen < 0 || payloadLen > RpsFrameCodec.MAX_PAYLOAD) {
                start += 1
                continue
            }
            val total = RpsFrameCodec.HEADER_LEN + payloadLen.toInt()
            if (end - start < total) return null
            val payload = buffer.copyOfRange(start + RpsFrameCodec.HEADER_LEN, start + total)
            start += total
            return RpsFrame(msgType, sessionId, msgId, unk, cmd, payload)
        }
    }

    private fun indexOfMagic(): Int {
        var i = start + 1
        while (i < end - 1) {
            if (buffer[i] == RpsFrameCodec.MAGIC_A.toByte() &&
                buffer[i + 1] == RpsFrameCodec.MAGIC_B.toByte()
            ) {
                return i
            }
            i++
        }
        return -1
    }

    private fun compact() {
        if (start == 0) return
        val size = end - start
        buffer.copyInto(buffer, 0, start, end)
        start = 0
        end = size
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        var target = buffer.size
        while (target < required) target *= 2
        buffer = buffer.copyOf(target)
    }
}

internal class XorKeystream(key: String) {
    private val keyBytes = key.toByteArray(Charsets.UTF_8)
    private var offset = 0

    init {
        require(keyBytes.isNotEmpty()) { "XOR key must not be empty" }
    }

    fun apply(data: ByteArray, from: Int = 0, length: Int = data.size - from) {
        if (length <= 0) return
        val k = keyBytes.size
        var pos = offset
        for (i in from until from + length) {
            data[i] = (data[i].toInt() xor keyBytes[pos % k].toInt()).toByte()
            pos++
        }
        offset = pos
    }
}

internal class HandshakeReader(private val socket: Socket) {

    data class Result(val json: String, val leftover: ByteArray)

    fun read(timeoutMs: Int): Result {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        val acc = ByteArrayOutputStream(512)
        val chunk = ByteArray(1024)
        while (System.nanoTime() < deadline) {
            val remaining = ((deadline - System.nanoTime()) / 1_000_000L).toInt().coerceAtLeast(1)
            socket.soTimeout = remaining
            val read = try {
                socket.getInputStream().read(chunk)
            } catch (_: SocketTimeoutException) {
                break
            }
            if (read < 0) break
            acc.write(chunk, 0, read)
            val data = acc.toByteArray()
            val marker = indexOf(data, TERMINATOR)
            if (marker >= 0) {
                val candidate = data.copyOfRange(0, marker)
                val text = decodeBase64Json(candidate)
                if (text != null) {
                    return Result(text, data.copyOfRange(marker + TERMINATOR.size, data.size))
                }
            }
            if (acc.size() > 8192) break
        }
        val received = acc.toByteArray()
        throw IrisProtocolException(
            IrisProtocolException.Stage.HANDSHAKE,
            "no_acknowledgement:bytes=${received.size}",
        )
    }

    private fun decodeBase64Json(raw: ByteArray): String? {
        val text = String(raw, Charsets.US_ASCII).trim()
        if (text.isEmpty()) return null
        val candidates = listOf(text, text.trimEnd('='))
        for (candidate in candidates) {
            val padded = candidate.padEnd((candidate.length + 3) / 4 * 4, '=')
            val decoded = runCatching { Base64.getDecoder().decode(padded) }.getOrNull() ?: continue
            val json = runCatching { String(decoded, Charsets.UTF_8) }.getOrNull() ?: continue
            if (json.trimStart().startsWith("{")) return json
        }
        return null
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (haystack.size < needle.size) return -1
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    companion object {
        val TERMINATOR = "XXEE".toByteArray(Charsets.US_ASCII)
    }
}

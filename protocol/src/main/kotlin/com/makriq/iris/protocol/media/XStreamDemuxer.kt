package com.makriq.iris.protocol.media

import com.makriq.iris.protocol.md5
import com.makriq.iris.protocol.readU16Le
import com.makriq.iris.protocol.readU24Le
import com.makriq.iris.protocol.readU32Le
import com.makriq.iris.protocol.startsWithAnnexB

/**
 * XStream demultiplexer.
 *
 * Extracts individual Annex-B video access units and G.711 A-law audio frames
 * from iCSee 6611 `DATA_CMD` payloads using a sliding byte buffer (no O(N²) array concat).
 */
object XStream {

    private val DECRYPT_TYPES = setOf(0xEC, 0xEE, 0xFC, 0xFE)
    private const val KEY_LEN = 0x80

    data class Frame(
        val type: Int,
        val headSize: Int,
        val payload: ByteArray,
        val rawPayload: ByteArray,
        val frameLength: Int,
    )

    fun buildKey(randomStr: String): ByteArray? {
        if (randomStr.isEmpty()) return null
        val source = randomStr.toByteArray(Charsets.UTF_8)
        if (source.size < 0x10) return ByteArray(KEY_LEN)
        val padded = ByteArray(0x24) { source.first() }
        source.copyInto(padded, 0, 0, minOf(source.size, 0x24))
        val key = ByteArray(KEY_LEN)
        for (i in 0 until 8) {
            md5(padded.copyOfRange(i * 4, i * 4 + 8)).copyInto(key, i * 16)
        }
        return key
    }

    fun headSizeFor(type: Int, data: ByteArray, offset: Int): Int = when (type) {
        0xEA, 0xEC, 0xED, 0xEE -> (data[offset + 4].toInt() and 0xFF) + 5
        0xFC, 0xF9, 0xFA, 0xFD -> 8
        else -> 0x10
    }

    fun payloadLengthFor(type: Int, data: ByteArray, offset: Int): Int = when (type) {
        0xEA -> data.readU16Le(offset + 0x12)
        0xEC -> data.readU32Le(offset + 0x14).toInt()
        0xED -> data.readU32Le(offset + 0x0C).toInt()
        0xEE -> data.readU32Le(offset + 0x10).toInt()
        0xF9, 0xFA -> data.readU16Le(offset + 0x06)
        0xFC -> 8 + data.readU32Le(offset + 0x0C).toInt()
        0xFD -> data.readU24Le(offset + 4)
        else -> data.readU24Le(offset + 0x0C)
    }

    fun decryptOffsetFor(type: Int, data: ByteArray, offset: Int): Int = when (type) {
        0xFC, 0xFE -> 0x10
        0xEC, 0xEE -> {
            val mode = (data[offset + 8].toInt() shr 2) and 0x0F
            if (mode == 0) 0x14 else 0x18
        }
        else -> headSizeFor(type, data, offset)
    }

    fun decryptInPlace(key: ByteArray?, frame: ByteArray, offset: Int) {
        if (key == null || key.size != KEY_LEN) return
        val n = frame.size
        val limit = minOf(KEY_LEN, n - offset)
        if (limit <= 0) return
        for (i in 0 until limit) {
            var value = frame[offset + i].toInt() and 0xFF
            value = value xor (key[((key[i].toInt() and 0xFF) + n) % KEY_LEN].toInt() and 0xFF)
            value = value xor (n % 0xFD)
            frame[offset + i] = value.toByte()
        }
    }

    fun consume(
        data: ByteArray,
        length: Int,
        key: ByteArray? = null,
        from: Int = 0,
    ): Pair<List<Frame>, Int> {
        val frames = ArrayList<Frame>(4)
        var index = from
        while (index + 4 <= length) {
            val start = indexOfStartCode(data, index, length)
            if (start < 0 || start + 5 > length) {
                index = if (start < 0) maxOf(index, length - 3) else start
                break
            }
            val type = data[start + 3].toInt() and 0xFF
            val head = runCatching { headSizeFor(type, data, start) }.getOrElse {
                index = start + 1
                continue
            }
            if (start + head > length) {
                index = start
                break
            }
            val payloadLen = runCatching { payloadLengthFor(type, data, start) }.getOrElse {
                index = start + 1
                continue
            }
            if (payloadLen < 0 || head + payloadLen <= 0 || head + payloadLen > MAX_FRAME_BYTES) {
                index = start + 1
                continue
            }
            val total = head + payloadLen
            if (start + total > length) {
                index = start
                break
            }
            val rawFrame = data.copyOfRange(start, start + total)
            val rawPayload = rawFrame.copyOfRange(head, total)
            if (key != null && type in DECRYPT_TYPES) {
                val decryptOffset = runCatching { decryptOffsetFor(type, data, start) }.getOrDefault(head)
                decryptInPlace(key, rawFrame, decryptOffset)
            }
            frames += Frame(
                type = type,
                headSize = head,
                payload = rawFrame.copyOfRange(head, total),
                rawPayload = rawPayload,
                frameLength = total,
            )
            index = start + total
        }
        return frames to index
    }

    private fun indexOfStartCode(data: ByteArray, from: Int, limit: Int): Int {
        var i = from
        while (i + 2 < limit) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                return i
            }
            i++
        }
        return -1
    }

    private const val MAX_FRAME_BYTES = 8 * 1024 * 1024
}

/**
 * Stateful demuxer that preserves individual Access Units (each video frame separate)
 * so hardware MediaCodec always receives clean one-frame buffers.
 */
class XStreamDemuxer {
    private var key: ByteArray? = null
    private var buffer = ByteArray(128 * 1024)
    private var size = 0

    fun setMediaKey(vekey1: String) {
        key = XStream.buildKey(vekey1)
    }

    fun reset() {
        size = 0
    }

    fun push(
        payload: ByteArray,
        onVideoUnit: (ByteArray) -> Unit,
        onAudioFrame: (ByteArray) -> Unit,
    ) {
        if (payload.isEmpty()) return
        ensureCapacity(size + payload.size)
        payload.copyInto(buffer, size)
        size += payload.size

        val (frames, consumed) = XStream.consume(buffer, size, key)
        if (consumed > 0) {
            val remaining = size - consumed
            if (remaining > 0) {
                buffer.copyInto(buffer, 0, consumed, size)
            }
            size = remaining
        }
        if (size > MAX_TAIL_BYTES) {
            // Protect against runaway garbage if stream ever loses sync.
            size = 0
        }

        for (frame in frames) {
            when (frame.type) {
                0xFC -> {
                    val decrypted = if (frame.payload.size > 8) {
                        frame.payload.copyOfRange(8, frame.payload.size)
                    } else {
                        ByteArray(0)
                    }
                    when {
                        decrypted.startsWithAnnexB() -> onVideoUnit(decrypted)
                        frame.rawPayload.size > 8 && frame.rawPayload.startsWithAnnexB(8) ->
                            onVideoUnit(frame.rawPayload.copyOfRange(8, frame.rawPayload.size))
                    }
                }

                0xFA -> {
                    if (frame.payload.isNotEmpty()) onAudioFrame(frame.payload)
                }

                0xFD, 0xEC, 0xED, 0xEE, 0xFE -> {
                    if (frame.payload.startsWithAnnexB()) onVideoUnit(frame.payload)
                }
            }
        }
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        var target = buffer.size
        while (target < required) target *= 2
        buffer = buffer.copyOf(target)
    }

    private companion object {
        const val MAX_TAIL_BYTES = 4 * 1024 * 1024
    }
}

/** Single canonical ITU-T G.711 A-law -> PCM16 decoder with a 256-entry lookup table. */
object G711Alaw {
    private val LUT = ShortArray(256) { decodeTableEntry(it) }

    fun decodeInto(source: ByteArray, destination: ShortArray): Int {
        val count = minOf(source.size, destination.size)
        for (i in 0 until count) {
            destination[i] = LUT[source[i].toInt() and 0xFF]
        }
        return count
    }

    fun decode(source: ByteArray): ShortArray {
        val out = ShortArray(source.size)
        decodeInto(source, out)
        return out
    }

    private fun decodeTableEntry(value: Int): Short {
        val a = value xor 0x55
        var magnitude = (a and 0x0F) shl 4
        when (val segment = (a and 0x70) shr 4) {
            0 -> magnitude += 8
            1 -> magnitude += 0x108
            else -> {
                magnitude += 0x108
                magnitude = magnitude shl (segment - 1)
            }
        }
        return if (a and 0x80 != 0) magnitude.toShort() else (-magnitude).toShort()
    }
}

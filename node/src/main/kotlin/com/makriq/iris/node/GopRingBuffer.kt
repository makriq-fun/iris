package com.makriq.iris.node

import com.makriq.iris.protocol.media.HevcNal

/**
 * Thread-safe RAM ring buffer of recent HEVC GOPs + interleaved G.711 A-law audio.
 *
 * Serves two purposes simultaneously:
 * 1. Instant Live WebSocket startup (`snapshotLatestGop`) so Android viewers get an
 *    immediate VPS/SPS/PPS + IDR keyframe within milliseconds.
 * 2. Motion pre-buffering (`snapshotPreBuffer`) for Option A (`keepStreamAlive = true`),
 *    ensuring the start of a motion event is never missed despite cloud alarm latency.
 */
class GopRingBuffer(
    private val maxDurationMs: Long = 15_000L,
    private val maxBytes: Long = 32L * 1024 * 1024,
) {
    sealed interface MediaChunk {
        val timestampMs: Long
        val bytes: ByteArray

        class Video(override val timestampMs: Long, override val bytes: ByteArray, val isKeyFrame: Boolean) : MediaChunk
        class Audio(override val timestampMs: Long, override val bytes: ByteArray) : MediaChunk
    }

    private class Gop(val startMs: Long) {
        val chunks = ArrayList<MediaChunk>(64)
        var totalBytes: Long = 0L

        fun add(chunk: MediaChunk) {
            chunks += chunk
            totalBytes += chunk.bytes.size
        }
    }

    private val lock = Any()
    private val gops = ArrayDeque<Gop>()
    private var totalBytes: Long = 0L
    private var cachedConfig: ByteArray? = null

    fun clear() = synchronized(lock) {
        gops.clear()
        totalBytes = 0L
        cachedConfig = null
    }

    fun pushVideo(annexB: ByteArray, timestampMs: Long = System.currentTimeMillis()): Boolean {
        val config = HevcNal.extractConfigBlob(annexB)
        val keyFrame = HevcNal.isKeyFrame(annexB)
        synchronized(lock) {
            if (config != null) {
                cachedConfig = config
            }
            if (keyFrame) {
                val frameBytes = if (config != null || cachedConfig == null) {
                    annexB
                } else {
                    cachedConfig!! + annexB
                }
                val gop = Gop(timestampMs)
                gop.add(MediaChunk.Video(timestampMs, frameBytes, isKeyFrame = true))
                gops.addLast(gop)
                totalBytes += frameBytes.size
                trimLocked(timestampMs)
            } else {
                val current = gops.lastOrNull() ?: return false
                current.add(MediaChunk.Video(timestampMs, annexB, isKeyFrame = false))
                totalBytes += annexB.size
                trimLocked(timestampMs)
            }
            return keyFrame
        }
    }

    fun pushAudio(alaw: ByteArray, timestampMs: Long = System.currentTimeMillis()) {
        if (alaw.isEmpty()) return
        synchronized(lock) {
            val current = gops.lastOrNull() ?: return
            current.add(MediaChunk.Audio(timestampMs, alaw))
            totalBytes += alaw.size
            trimLocked(timestampMs)
        }
    }

    /** Returns the most recent complete/in-progress GOP (always starts with parameter sets + IDR). */
    fun snapshotLatestGop(): List<MediaChunk> = synchronized(lock) {
        val latest = gops.lastOrNull() ?: return emptyList()
        ArrayList(latest.chunks)
    }

    /** Returns all buffered GOPs covering up to `maxDurationMs` for motion pre-buffer dump. */
    fun snapshotPreBuffer(): List<MediaChunk> = synchronized(lock) {
        if (gops.isEmpty()) return emptyList()
        val out = ArrayList<MediaChunk>(gops.sumOf { it.chunks.size })
        for (gop in gops) {
            out.addAll(gop.chunks)
        }
        out
    }

    /** Returns the latest keyframe prefixed with VPS/SPS/PPS for preview JPEG extraction. */
    fun latestKeyFrame(): ByteArray? = synchronized(lock) {
        val firstChunk = gops.lastOrNull()?.chunks?.firstOrNull() as? MediaChunk.Video
        firstChunk?.bytes
    }

    private fun trimLocked(nowMs: Long) {
        // Always keep at least 1 GOP in buffer so Live & pre-buffer have a valid keyframe.
        while (gops.size > 1) {
            val oldest = gops.first()
            val next = gops[1]
            val tooOld = (nowMs - next.startMs) > maxDurationMs
            val tooBig = totalBytes > maxBytes
            if (!tooOld && !tooBig) break
            gops.removeFirst()
            totalBytes -= oldest.totalBytes
        }
    }
}

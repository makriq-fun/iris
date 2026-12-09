package com.makriq.iris.node

import com.makriq.iris.protocol.media.HevcNal
import org.slf4j.LoggerFactory
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

data class FinalizedClip(
    val id: String,
    val file: File,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val durationSeconds: Int,
    val sizeBytes: Long,
)

/**
 * Deadlock-free variable-frame-rate MP4 clip builder backed by
 * `ffmpeg -c:v copy -c:a aac -movflags +faststart`.
 *
 * Incoming Annex-B HEVC frames are wrapped on the fly into an MPEG-TS (`.ts`) stream
 * with exact 90 kHz wall-clock PTS timestamps per frame, so variable camera FPS
 * (e.g. 20 fps daytime -> 10 fps night) stays 1:1 in real time and in sync with audio
 * without transcoding video.
 */
class Mp4Muxer(
    private val dataDir: File,
    private val ffmpegBin: String = "ffmpeg",
) {
    private val log = LoggerFactory.getLogger(Mp4Muxer::class.java)
    private val tmpDir = File(dataDir, "tmp").apply { mkdirs() }

    /**
     * Removes leftover temporary files in `tmp/`.
     * Pass `olderThanMs = 0L` on startup to clean everything, or e.g. 6 hours during retention.
     */
    fun cleanupOrphanedTempFiles(olderThanMs: Long = 0L, nowMs: Long = System.currentTimeMillis()): Int {
        val files = tmpDir.listFiles() ?: return 0
        var removed = 0
        for (file in files) {
            if (!file.isFile) continue
            if (olderThanMs <= 0L || (nowMs - file.lastModified()) >= olderThanMs) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    removed++
                }
            }
        }
        if (removed > 0) {
            log.info("Cleaned up {} orphaned temp file(s) in {}", removed, tmpDir.absolutePath)
        }
        return removed
    }

    inner class ClipWriter(
        val id: String = UUID.randomUUID().toString().replace("-", "").take(16),
        val startEpochMs: Long = System.currentTimeMillis(),
    ) : Closeable {
        private val videoFile = File(tmpDir, "$id.ts")
        private val audioFile = File(tmpDir, "$id.alaw")
        private val videoOut = BufferedOutputStream(FileOutputStream(videoFile), 64 * 1024)
        private val audioOut = BufferedOutputStream(FileOutputStream(audioFile), 16 * 1024)
        private val tsWriter = HevcTsWriter(videoOut)

        var frameCount: Int = 0
            private set
        var firstFrameMs: Long = 0L
            private set
        var lastFrameMs: Long = startEpochMs
            private set
        var audioBytes: Long = 0L
            private set
        private var lastPts90k: Long = -90L
        private var closed = false

        fun writeVideo(annexB: ByteArray, timestampMs: Long = System.currentTimeMillis()) {
            if (closed || annexB.isEmpty()) return
            if (firstFrameMs == 0L) firstFrameMs = timestampMs
            lastFrameMs = maxOf(lastFrameMs, timestampMs)
            val rawPts = ((timestampMs - firstFrameMs).coerceAtLeast(0L) * 90L)
            val monotonicPts = if (rawPts <= lastPts90k) lastPts90k + 90L else rawPts
            lastPts90k = monotonicPts
            val isKey = frameCount == 0 || HevcNal.isKeyFrame(annexB)
            tsWriter.writeAccessUnit(annexB, pts90k = monotonicPts, isKeyFrame = isKey)
            frameCount++
        }

        fun writeAudio(alaw: ByteArray) {
            if (closed || alaw.isEmpty()) return
            audioOut.write(alaw)
            audioBytes += alaw.size
        }

        fun finalizeToMp4(targetFile: File): FinalizedClip? {
            closeStreams()
            if (frameCount < 2 || !videoFile.exists() || videoFile.length() == 0L) {
                cleanupTemp()
                return null
            }

            targetFile.parentFile?.mkdirs()
            val effectiveStart = if (firstFrameMs > 0L) firstFrameMs else startEpochMs
            val effectiveEnd = maxOf(lastFrameMs, effectiveStart + 1_000L)
            val elapsedSeconds = ((effectiveEnd - effectiveStart) / 1000.0).coerceAtLeast(1.0)
            val hasAudio = audioBytes > 0L && audioFile.exists() && audioFile.length() > 0L

            val cmd = buildList {
                add(ffmpegBin)
                add("-y")
                add("-loglevel")
                add("error")
                add("-f")
                add("mpegts")
                add("-i")
                add(videoFile.absolutePath)
                if (hasAudio) {
                    add("-f")
                    add("alaw")
                    add("-ar")
                    add("8000")
                    add("-ac")
                    add("1")
                    add("-i")
                    add(audioFile.absolutePath)
                }
                add("-map")
                add("0:v:0")
                if (hasAudio) {
                    add("-map")
                    add("1:a:0")
                }
                add("-c:v")
                add("copy")
                if (hasAudio) {
                    add("-c:a")
                    add("aac")
                    add("-b:a")
                    add("32k")
                    add("-shortest")
                } else {
                    add("-an")
                }
                add("-movflags")
                add("+faststart")
                add(targetFile.absolutePath)
            }

            val ok = runFfmpeg(cmd, timeoutSeconds = 120)
            cleanupTemp()
            if (!ok || !targetFile.exists() || targetFile.length() == 0L) {
                runCatching { targetFile.delete() }
                return null
            }
            return FinalizedClip(
                id = id,
                file = targetFile,
                startEpochMs = effectiveStart,
                endEpochMs = effectiveEnd,
                durationSeconds = elapsedSeconds.toInt().coerceAtLeast(1),
                sizeBytes = targetFile.length(),
            )
        }

        fun abort() {
            closeStreams()
            cleanupTemp()
        }

        override fun close() {
            abort()
        }

        private fun closeStreams() {
            if (closed) return
            closed = true
            runCatching { videoOut.flush(); videoOut.close() }
            runCatching { audioOut.flush(); audioOut.close() }
        }

        private fun cleanupTemp() {
            runCatching { videoFile.delete() }
            runCatching { audioFile.delete() }
        }
    }

    /** Decodes a single HEVC keyframe (with VPS/SPS/PPS) into a compact JPEG preview. */
    fun extractPreviewJpeg(keyFrameAnnexB: ByteArray, targetJpg: File): Boolean {
        if (keyFrameAnnexB.isEmpty()) return false
        targetJpg.parentFile?.mkdirs()
        val tmpOut = File(targetJpg.parentFile, "${targetJpg.name}.tmp.jpg")
        val cmd = listOf(
            ffmpegBin,
            "-y",
            "-loglevel", "error",
            "-f", "hevc",
            "-i", "pipe:0",
            "-frames:v", "1",
            "-vf", "scale='min(960,iw)':-2",
            "-q:v", "5",
            tmpOut.absolutePath,
        )
        return try {
            val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
            runCatching {
                process.outputStream.use { it.write(keyFrameAnnexB) }
            }
            val stderr = process.inputStream.bufferedReader().readText()
            val finished = process.waitFor(15, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                runCatching { tmpOut.delete() }
                return false
            }
            if (process.exitValue() == 0 && tmpOut.exists() && tmpOut.length() > 0L) {
                if (!tmpOut.renameTo(targetJpg)) {
                    targetJpg.writeBytes(tmpOut.readBytes())
                    runCatching { tmpOut.delete() }
                }
                true
            } else {
                if (stderr.isNotBlank()) log.debug("Preview ffmpeg failed: {}", stderr.trim())
                runCatching { tmpOut.delete() }
                false
            }
        } catch (err: Throwable) {
            log.debug("Preview extraction error: {}", err.message)
            runCatching { tmpOut.delete() }
            false
        }
    }

    private fun runFfmpeg(cmd: List<String>, timeoutSeconds: Long): Boolean {
        return try {
            val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                log.warn("ffmpeg timed out after {}s", timeoutSeconds)
                return false
            }
            if (process.exitValue() != 0) {
                log.warn("ffmpeg exited {}: {}", process.exitValue(), output.trim())
                false
            } else {
                true
            }
        } catch (err: Throwable) {
            log.warn("Failed to run ffmpeg ({}): {}", ffmpegBin, err.message)
            false
        }
    }
}

/**
 * Minimal spec-compliant MPEG-TS packetizer for Annex-B HEVC (`stream_type = 0x24`)
 * preserving exact 90 kHz PTS timestamps per frame.
 */
internal class HevcTsWriter(private val out: OutputStream) {
    private val packet = ByteArray(TS_PACKET_SIZE)
    private var patCc = 0
    private var pmtCc = 0
    private var videoCc = 0
    private var wroteTables = false

    fun writeAccessUnit(annexB: ByteArray, pts90k: Long, isKeyFrame: Boolean) {
        if (annexB.isEmpty()) return
        if (!wroteTables || isKeyFrame) {
            writePat()
            writePmt()
            wroteTables = true
        }

        // Build PES header with 33-bit PTS (14 bytes total).
        val pesHeader = ByteArray(14)
        pesHeader[0] = 0x00
        pesHeader[1] = 0x00
        pesHeader[2] = 0x01
        pesHeader[3] = 0xE0.toByte() // video stream 0
        pesHeader[4] = 0x00 // unbounded PES packet length (standard for video)
        pesHeader[5] = 0x00
        pesHeader[6] = 0x80.toByte() // MPEG-2 PES marker bits
        pesHeader[7] = 0x80.toByte() // PTS_DTS_flags = 10 (PTS only)
        pesHeader[8] = 0x05 // PES_header_data_length = 5 bytes
        writePts(pesHeader, 9, pts90k and 0x1_FFFF_FFFFL)

        // Prepend HEVC AUD NAL (type 35 = 0x46) so ffmpeg cleanly delimits Access Units.
        val needsAud = !(annexB.size >= 5 && annexB[0] == 0.toByte() && annexB[1] == 0.toByte() &&
            annexB[2] == 0.toByte() && annexB[3] == 1.toByte() && ((annexB[4].toInt() shr 1) and 0x3F) == 35)
        val totalLen = pesHeader.size + (if (needsAud) AUD_NAL.size else 0) + annexB.size
        val payload = ByteArray(totalLen)
        var pos = 0
        pesHeader.copyInto(payload, pos); pos += pesHeader.size
        if (needsAud) {
            AUD_NAL.copyInto(payload, pos); pos += AUD_NAL.size
        }
        annexB.copyInto(payload, pos)

        var offset = 0
        var first = true
        while (offset < payload.size) {
            val remaining = payload.size - offset
            val includePcr = first && isKeyFrame
            val pcrAdaptationLen = if (includePcr) 8 else 0 // 1 len + 1 flags + 6 PCR bytes
            val maxPayload = TS_PACKET_SIZE - 4 - pcrAdaptationLen

            packet[0] = 0x47
            packet[1] = ((if (first) 0x40 else 0x00) or ((VIDEO_PID shr 8) and 0x1F)).toByte()
            packet[2] = (VIDEO_PID and 0xFF).toByte()

            if (remaining >= maxPayload && !includePcr) {
                packet[3] = (0x10 or (videoCc and 0x0F)).toByte()
                videoCc = (videoCc + 1) and 0x0F
                payload.copyInto(packet, 4, offset, offset + maxPayload)
                offset += maxPayload
            } else {
                // Adaptation field + payload (with optional PCR + stuffing)
                val dataBytes = minOf(remaining, maxPayload)
                val stuffing = maxPayload - dataBytes
                val adaptFieldLen = (if (includePcr) 7 else 0) + stuffing
                // When adaptFieldLen == 0 we only have the 1-byte adaptation_field_length = 0
                packet[3] = (0x30 or (videoCc and 0x0F)).toByte()
                videoCc = (videoCc + 1) and 0x0F
                var cursor = 4
                if (includePcr) {
                    packet[cursor++] = adaptFieldLen.toByte()
                    packet[cursor++] = (0x10 or if (isKeyFrame) 0x40 else 0x00).toByte() // PCR_flag + RAI
                    writePcr(packet, cursor, pts90k and 0x1_FFFF_FFFFL)
                    cursor += 6
                    for (i in 0 until stuffing) packet[cursor++] = 0xFF.toByte()
                } else {
                    val totalAdapt = TS_PACKET_SIZE - 4 - dataBytes // >= 1
                    packet[cursor++] = (totalAdapt - 1).toByte()
                    if (totalAdapt >= 2) {
                        packet[cursor++] = 0x00 // flags
                        for (i in 0 until totalAdapt - 2) packet[cursor++] = 0xFF.toByte()
                    }
                }
                payload.copyInto(packet, cursor, offset, offset + dataBytes)
                offset += dataBytes
            }
            out.write(packet, 0, TS_PACKET_SIZE)
            first = false
        }
    }

    private fun writePat() {
        val section = byteArrayOf(
            0x00, // table_id = PAT
            0xB0.toByte(), 0x0D, // section_syntax_indicator + section_length = 13
            0x00, 0x01, // transport_stream_id = 1
            0xC1.toByte(), // version=0, current_next=1
            0x00, 0x00, // section_number, last_section_number
            0x00, 0x01, // program_number = 1
            (0xE0 or ((PMT_PID shr 8) and 0x1F)).toByte(), (PMT_PID and 0xFF).toByte(),
        )
        writePsi(pid = PAT_PID, section = section, cc = patCc)
        patCc = (patCc + 1) and 0x0F
    }

    private fun writePmt() {
        val section = byteArrayOf(
            0x02, // table_id = PMT
            0xB0.toByte(), 0x12, // section_length = 18
            0x00, 0x01, // program_number = 1
            0xC1.toByte(), // version=0, current_next=1
            0x00, 0x00, // section_number, last_section_number
            (0xE0 or ((VIDEO_PID shr 8) and 0x1F)).toByte(), (VIDEO_PID and 0xFF).toByte(), // PCR_PID
            0xF0.toByte(), 0x00, // program_info_length = 0
            0x24, // stream_type = 0x24 (HEVC / H.265)
            (0xE0 or ((VIDEO_PID shr 8) and 0x1F)).toByte(), (VIDEO_PID and 0xFF).toByte(),
            0xF0.toByte(), 0x00, // ES_info_length = 0
        )
        writePsi(pid = PMT_PID, section = section, cc = pmtCc)
        pmtCc = (pmtCc + 1) and 0x0F
    }

    private fun writePsi(pid: Int, section: ByteArray, cc: Int) {
        packet.fill(0xFF.toByte())
        packet[0] = 0x47
        packet[1] = (0x40 or ((pid shr 8) and 0x1F)).toByte()
        packet[2] = (pid and 0xFF).toByte()
        packet[3] = (0x10 or (cc and 0x0F)).toByte()
        packet[4] = 0x00 // pointer_field
        section.copyInto(packet, 5)
        val crc = mpegCrc32(section)
        val crcOff = 5 + section.size
        packet[crcOff] = ((crc ushr 24) and 0xFF).toByte()
        packet[crcOff + 1] = ((crc ushr 16) and 0xFF).toByte()
        packet[crcOff + 2] = ((crc ushr 8) and 0xFF).toByte()
        packet[crcOff + 3] = (crc and 0xFF).toByte()
        out.write(packet, 0, TS_PACKET_SIZE)
    }

    private fun writePts(buf: ByteArray, offset: Int, pts: Long) {
        buf[offset] = (0x21 or (((pts ushr 30) and 0x07).toInt() shl 1)).toByte()
        buf[offset + 1] = ((pts ushr 22) and 0xFF).toByte()
        buf[offset + 2] = (0x01 or (((pts ushr 15) and 0x7F).toInt() shl 1)).toByte()
        buf[offset + 3] = ((pts ushr 7) and 0xFF).toByte()
        buf[offset + 4] = (0x01 or ((pts and 0x7F).toInt() shl 1)).toByte()
    }

    private fun writePcr(buf: ByteArray, offset: Int, pcrBase: Long) {
        buf[offset] = ((pcrBase ushr 25) and 0xFF).toByte()
        buf[offset + 1] = ((pcrBase ushr 17) and 0xFF).toByte()
        buf[offset + 2] = ((pcrBase ushr 9) and 0xFF).toByte()
        buf[offset + 3] = ((pcrBase ushr 1) and 0xFF).toByte()
        buf[offset + 4] = (((pcrBase and 0x01) shl 7) or 0x7E).toByte()
        buf[offset + 5] = 0x00
    }

    private companion object {
        const val TS_PACKET_SIZE = 188
        const val PAT_PID = 0x0000
        const val PMT_PID = 0x1000
        const val VIDEO_PID = 0x0100
        val AUD_NAL = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x46, 0x01, 0x50)

        fun mpegCrc32(data: ByteArray): Int {
            var crc = -1
            for (b in data) {
                crc = crc xor ((b.toInt() and 0xFF) shl 24)
                repeat(8) {
                    crc = if ((crc and Int.MIN_VALUE) != 0) {
                        (crc shl 1) xor 0x04C11DB7
                    } else {
                        crc shl 1
                    }
                }
            }
            return crc
        }
    }
}

package com.makriq.iris.node

import org.slf4j.LoggerFactory
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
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
 * Deadlock-free MP4 clip builder backed by `ffmpeg -c:v copy -c:a aac -movflags +faststart`.
 *
 * Raw HEVC Annex-B frames and G.711 A-law audio are buffered to temporary files during
 * recording and remuxed once the clip closes, computing the exact observed FPS so playback
 * speed matches real time without transcoding video.
 */
class Mp4Muxer(
    private val dataDir: File,
    private val ffmpegBin: String = "ffmpeg",
) {
    private val log = LoggerFactory.getLogger(Mp4Muxer::class.java)
    private val tmpDir = File(dataDir, "tmp").apply { mkdirs() }

    inner class ClipWriter(
        val id: String = UUID.randomUUID().toString().replace("-", "").take(16),
        val startEpochMs: Long = System.currentTimeMillis(),
    ) : Closeable {
        private val videoFile = File(tmpDir, "$id.h265")
        private val audioFile = File(tmpDir, "$id.alaw")
        private val videoOut = BufferedOutputStream(FileOutputStream(videoFile), 64 * 1024)
        private val audioOut = BufferedOutputStream(FileOutputStream(audioFile), 16 * 1024)

        var frameCount: Int = 0
            private set
        var firstFrameMs: Long = 0L
            private set
        var lastFrameMs: Long = startEpochMs
            private set
        var audioBytes: Long = 0L
            private set
        private var closed = false

        fun writeVideo(annexB: ByteArray, timestampMs: Long = System.currentTimeMillis()) {
            if (closed || annexB.isEmpty()) return
            if (firstFrameMs == 0L) firstFrameMs = timestampMs
            lastFrameMs = maxOf(lastFrameMs, timestampMs)
            videoOut.write(annexB)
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
            val fps = (frameCount / elapsedSeconds).coerceIn(1.0, 60.0)
            val fpsFormatted = String.format(Locale.US, "%.3f", fps)
            val hasAudio = audioBytes > 0L && audioFile.exists() && audioFile.length() > 0L

            val cmd = buildList {
                add(ffmpegBin)
                add("-y")
                add("-loglevel")
                add("error")
                add("-fflags")
                add("+genpts")
                add("-r")
                add(fpsFormatted)
                add("-f")
                add("hevc")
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

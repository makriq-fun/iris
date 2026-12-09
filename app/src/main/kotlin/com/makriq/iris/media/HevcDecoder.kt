package com.makriq.iris.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface

/**
 * Thread-safe hardware HEVC decoder rendering directly onto a [Surface].
 *
 * Key improvements over naive implementations:
 * - All lifecycle and frame submission methods synchronize on [lock] (no UI/IO races).
 * - Caches VPS/SPS/PPS parameter sets so surface reattachment resumes cleanly.
 * - Uses `MediaCodec.setOutputSurface()` (API 23+) when the Surface swaps mid-stream.
 * - Uses real monotonic arrival timestamps and enables `KEY_LOW_LATENCY` on API 30+.
 */
class HevcDecoder(
    private val onSizeChanged: (HevcSpsParser.VideoSize) -> Unit = {},
    private val onFirstFrameRendered: () -> Unit = {},
) {
    private val lock = Any()
    private val bufferInfo = MediaCodec.BufferInfo()

    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var cachedConfig: ByteArray? = null
    private var configuredSize: HevcSpsParser.VideoSize? = null
    private var firstFrameNanos: Long = 0L
    private var renderedFirstFrame: Boolean = false

    @Volatile
    var currentSize: HevcSpsParser.VideoSize? = null
        private set

    fun attach(newSurface: Surface) {
        synchronized(lock) {
            if (surface === newSurface) return
            surface = newSurface
            val active = codec
            if (active != null) {
                val swapped = runCatching { active.setOutputSurface(newSurface) }.isSuccess
                if (!swapped) {
                    Log.w(TAG, "setOutputSurface failed, rebuilding codec")
                    releaseCodecLocked()
                }
            }
        }
    }

    fun detach() = synchronized(lock) {
        releaseCodecLocked()
        surface = null
    }

    /** Resets codec state for a new stream or quality change while keeping the attached Surface. */
    fun resetForNewStream() = synchronized(lock) {
        releaseCodecLocked()
        cachedConfig = null
        configuredSize = null
        currentSize = null
        firstFrameNanos = 0L
        renderedFirstFrame = false
    }

    fun submit(accessUnit: ByteArray) {
        synchronized(lock) {
            if (accessUnit.isEmpty()) return
            val target = surface ?: return

            val spsSize = HevcSpsParser.findSize(accessUnit)
            HevcSpsParser.extractConfigBlob(accessUnit)?.let { cachedConfig = it }

            // If stream resolution changed (e.g., HD <-> SD), rebuild the decoder cleanly.
            if (spsSize != null && configuredSize != null && spsSize != configuredSize) {
                Log.i(TAG, "Resolution changed ${configuredSize} -> $spsSize, recreating decoder")
                releaseCodecLocked()
            }

            val active = codec ?: run {
                val size = spsSize ?: configuredSize ?: return
                startLocked(target, size)?.also { created ->
                    // If we recovered after detach without SPS in this unit, feed cached config first.
                    val config = cachedConfig
                    if (spsSize == null && config != null) {
                        queueLocked(created, config, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                    }
                } ?: return
            }

            if (firstFrameNanos == 0L) firstFrameNanos = System.nanoTime()
            queueLocked(active, accessUnit, flags = 0)
            drainLocked(active)
        }
    }

    fun release() = synchronized(lock) {
        releaseCodecLocked()
        surface = null
        cachedConfig = null
        configuredSize = null
        currentSize = null
    }

    private fun startLocked(target: Surface, size: HevcSpsParser.VideoSize): MediaCodec? = runCatching {
        val format = MediaFormat.createVideoFormat(MIME, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(size.width * size.height, 1024 * 1024))
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
        }
        val created = MediaCodec.createDecoderByType(MIME)
        created.configure(format, target, null, 0)
        created.start()
        codec = created
        configuredSize = size
        currentSize = size
        firstFrameNanos = 0L
        onSizeChanged(size)
        Log.i(TAG, "HEVC decoder started at ${size.width}x${size.height}")
        created
    }.onFailure {
        Log.w(TAG, "Cannot start HEVC decoder at ${size.width}x${size.height}", it)
    }.getOrNull()

    private fun queueLocked(active: MediaCodec, data: ByteArray, flags: Int) {
        try {
            var inputIndex = active.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (inputIndex < 0) {
                // Drain output buffers once to free up input slots before giving up.
                drainLocked(active)
                inputIndex = active.dequeueInputBuffer(INPUT_TIMEOUT_US)
            }
            if (inputIndex < 0) return
            val buffer = active.getInputBuffer(inputIndex) ?: return
            if (buffer.capacity() < data.size) {
                active.queueInputBuffer(inputIndex, 0, 0, 0L, 0)
                return
            }
            buffer.clear()
            buffer.put(data)
            val ptsUs = if (firstFrameNanos == 0L) 0L else (System.nanoTime() - firstFrameNanos) / 1_000L
            active.queueInputBuffer(inputIndex, 0, data.size, ptsUs, flags)
        } catch (err: MediaCodec.CodecException) {
            Log.w(TAG, "MediaCodec error on queue, resetting", err)
            releaseCodecLocked()
        } catch (err: Exception) {
            Log.w(TAG, "Failed queuing HEVC frame", err)
        }
    }

    private fun drainLocked(active: MediaCodec) {
        try {
            while (true) {
                val outIndex = active.dequeueOutputBuffer(bufferInfo, 0)
                when {
                    outIndex >= 0 -> {
                        active.releaseOutputBuffer(outIndex, true)
                        if (!renderedFirstFrame) {
                            renderedFirstFrame = true
                            onFirstFrameRendered()
                        }
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = active.outputFormat
                        val w = readCroppedWidth(fmt)
                        val h = readCroppedHeight(fmt)
                        if (w > 0 && h > 0) {
                            val next = HevcSpsParser.VideoSize(w, h)
                            if (next != currentSize) {
                                currentSize = next
                                onSizeChanged(next)
                            }
                        }
                    }
                    else -> return
                }
            }
        } catch (err: MediaCodec.CodecException) {
            Log.w(TAG, "MediaCodec error on drain, resetting", err)
            releaseCodecLocked()
        } catch (_: Exception) {
            return
        }
    }

    private fun readCroppedWidth(format: MediaFormat): Int {
        if (format.containsKey("crop-left") && format.containsKey("crop-right")) {
            return format.getInteger("crop-right") - format.getInteger("crop-left") + 1
        }
        return if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 0
    }

    private fun readCroppedHeight(format: MediaFormat): Int {
        if (format.containsKey("crop-top") && format.containsKey("crop-bottom")) {
            return format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1
        }
        return if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 0
    }

    private fun releaseCodecLocked() {
        val current = codec ?: return
        codec = null
        runCatching { current.stop() }
        runCatching { current.release() }
    }

    private companion object {
        const val TAG = "HevcDecoder"
        const val MIME = "video/hevc"
        const val INPUT_TIMEOUT_US = 15_000L
    }
}

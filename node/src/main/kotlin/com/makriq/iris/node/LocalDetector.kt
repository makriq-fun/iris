package com.makriq.iris.node

import com.makriq.iris.protocol.node.NodeDetectionBoxDto
import com.makriq.iris.protocol.node.NodeDetectionStatsDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.BufferedReader
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

/** Event emitted by [LocalDetector] when confirmation rules pass. */
data class LocalDetectionEvent(
    val epochMs: Long,
    val lens: DetectionLens,
    val boxes: List<NodeDetectionBoxDto>,
    val maxConfidence: Double,
    val emitAlert: Boolean,
    val rgbFrame: ByteArray?,
    val frameWidth: Int,
    val frameHeight: Int,
)

data class FilterOutcome(
    val keptBoxes: List<NodeDetectionBoxDto>,
    val confirmed: Boolean,
    val emitAlert: Boolean,
    val droppedByZone: Int,
    val droppedBySize: Int,
    val droppedByMotion: Int = 0,
)

/**
 * Lightweight background-subtraction motion gate operating on a downsampled luma grid.
 *
 * Compensates for global exposure/cloud brightness shifts and fast-adapts on sudden
 * full-frame transitions (IR cut switch, reconnect, strong glare) while filtering out
 * stationary false positives (walls, shadows, garden clutter, hanging cloth).
 */
class MotionGate(private val config: DetectionMotionConfig) {

    data class FrameAnalysis(
        val ready: Boolean,
        val globalShift: Boolean,
        val gridW: Int,
        val gridH: Int,
        val changed: BooleanArray?,
        val globalChangedRatio: Double,
    ) {
        fun changedRatioIn(rect: NormalizedRect): Double {
            val mask = changed ?: return 0.0
            if (!ready || globalShift || gridW <= 0 || gridH <= 0) return 0.0
            val gx0 = (rect.x0 * gridW).toInt().coerceIn(0, gridW - 1)
            val gy0 = (rect.y0 * gridH).toInt().coerceIn(0, gridH - 1)
            val gx1 = (kotlin.math.ceil(rect.x1 * gridW).toInt() - 1).coerceIn(gx0, gridW - 1)
            val gy1 = (kotlin.math.ceil(rect.y1 * gridH).toInt() - 1).coerceIn(gy0, gridH - 1)
            var total = 0
            var active = 0
            for (gy in gy0..gy1) {
                val rowOff = gy * gridW
                for (gx in gx0..gx1) {
                    total++
                    if (mask[rowOff + gx]) active++
                }
            }
            return if (total > 0) active.toDouble() / total else 0.0
        }

        companion object {
            val UNAVAILABLE = FrameAnalysis(
                ready = false,
                globalShift = false,
                gridW = 0,
                gridH = 0,
                changed = null,
                globalChangedRatio = 0.0,
            )
        }
    }

    private var bg: FloatArray? = null
    private var bgW: Int = 0
    private var bgH: Int = 0

    @Synchronized
    fun reset() {
        bg = null
        bgW = 0
        bgH = 0
    }

    @Synchronized
    fun analyze(rgb: ByteArray, width: Int, height: Int): FrameAnalysis {
        if (!config.enabled || width <= 0 || height <= 0 || rgb.size < width * height * 3) {
            return FrameAnalysis.UNAVAILABLE
        }
        val gw = (width / 8).coerceIn(16, 80).coerceAtMost(width)
        val gh = (height / 8).coerceIn(9, 45).coerceAtMost(height)
        val cells = gw * gh
        val cur = FloatArray(cells)

        for (gy in 0 until gh) {
            val y0 = (gy * height) / gh
            val y1 = (((gy + 1) * height) / gh).coerceAtLeast(y0 + 1).coerceAtMost(height)
            val yStep = ((y1 - y0) / 4).coerceAtLeast(1)
            for (gx in 0 until gw) {
                val x0 = (gx * width) / gw
                val x1 = (((gx + 1) * width) / gw).coerceAtLeast(x0 + 1).coerceAtMost(width)
                val xStep = ((x1 - x0) / 4).coerceAtLeast(1)
                var sum = 0
                var count = 0
                var y = y0
                while (y < y1) {
                    val rowOff = y * width * 3
                    var x = x0
                    while (x < x1) {
                        val idx = rowOff + x * 3
                        val r = rgb[idx].toInt() and 0xFF
                        val g = rgb[idx + 1].toInt() and 0xFF
                        val b = rgb[idx + 2].toInt() and 0xFF
                        sum += (r * 77 + g * 150 + b * 29) ushr 8
                        count++
                        x += xStep
                    }
                    y += yStep
                }
                cur[gy * gw + gx] = if (count > 0) sum.toFloat() / count else 0f
            }
        }

        val prevBg = bg
        if (prevBg == null || bgW != gw || bgH != gh) {
            bg = cur
            bgW = gw
            bgH = gh
            return FrameAnalysis(
                ready = false,
                globalShift = false,
                gridW = gw,
                gridH = gh,
                changed = null,
                globalChangedRatio = 0.0,
            )
        }

        var shiftSum = 0.0
        for (i in 0 until cells) {
            shiftSum += (cur[i] - prevBg[i])
        }
        val meanShift = (shiftSum / cells).toFloat()
        val threshold = config.pixelThreshold.toFloat()

        val changed = BooleanArray(cells)
        var changedCount = 0
        for (i in 0 until cells) {
            val diff = kotlin.math.abs((cur[i] - prevBg[i]) - meanShift)
            if (diff >= threshold) {
                changed[i] = true
                changedCount++
            }
        }

        val globalRatio = changedCount.toDouble() / cells
        if (globalRatio > config.maxGlobalChangedRatio) {
            // Sudden whole-frame brightness/scene jump (IR cut, glare, exposure): re-sync fast.
            for (i in 0 until cells) {
                prevBg[i] += 0.5f * (cur[i] - prevBg[i])
            }
            return FrameAnalysis(
                ready = true,
                globalShift = true,
                gridW = gw,
                gridH = gh,
                changed = changed,
                globalChangedRatio = globalRatio,
            )
        }

        val bgAlpha = config.backgroundAlpha.toFloat()
        val fgAlpha = bgAlpha * 0.5f
        for (i in 0 until cells) {
            val a = if (changed[i]) fgAlpha else bgAlpha
            prevBg[i] += a * (cur[i] - prevBg[i])
        }

        return FrameAnalysis(
            ready = true,
            globalShift = false,
            gridW = gw,
            gridH = gh,
            changed = changed,
            globalChangedRatio = globalRatio,
        )
    }
}

/**
 * Pure deterministic detection post-processor:
 * - score, top-class, bounding-box size/aspect-ratio, exclusion-zone, and motion-gate filtering
 * - sliding-window multi-frame confirmation (`hits` within last `window` frames and `maxWindowSeconds`)
 * - alert cooldown (while keeping `confirmed=true` so active HD recordings extend seamlessly)
 */
class DetectionFilter(private val config: DetectionConfig) {
    private data class WindowHit(val epochMs: Long, val hasDetection: Boolean)

    private val history = ArrayDeque<WindowHit>()
    private val motionGate = MotionGate(config.motion)
    private var lastEmitMs: Long = 0L

    val rawDetections = AtomicLong(0L)
    val filteredByZone = AtomicLong(0L)
    val filteredBySize = AtomicLong(0L)
    val filteredByMotion = AtomicLong(0L)
    val confirmedFrames = AtomicLong(0L)
    val eventsTriggered = AtomicLong(0L)

    @Synchronized
    fun resetWindow() {
        history.clear()
        motionGate.reset()
    }

    @Synchronized
    fun evaluate(
        rawBoxes: List<NodeDetectionBoxDto>,
        epochMs: Long,
        rgbFrame: ByteArray? = null,
        frameWidth: Int = 0,
        frameHeight: Int = 0,
    ): FilterOutcome {
        val motionAnalysis = if (config.motion.enabled && rgbFrame != null && frameWidth > 0 && frameHeight > 0) {
            motionGate.analyze(rgbFrame, frameWidth, frameHeight)
        } else {
            null
        }

        var droppedZone = 0
        var droppedSize = 0
        var droppedMotion = 0
        val kept = ArrayList<NodeDetectionBoxDto>(rawBoxes.size)

        for (box in rawBoxes) {
            if (box.score < config.confidence) continue
            if (config.requirePersonTopClass && box.topClass != 0) continue

            rawDetections.incrementAndGet()

            val rect = NormalizedRect(box.x0, box.y0, box.x1, box.y1)
            val h = (box.y1 - box.y0).coerceAtLeast(0.0)
            val w = (box.x1 - box.x0).coerceAtLeast(0.0)
            val area = w * h
            val aspectRatio = if (h > 0.0) w / h else 0.0
            if (h < config.minBoxHeight ||
                h > config.maxBoxHeight ||
                w < config.minBoxWidth ||
                area < config.minBoxArea ||
                aspectRatio < config.minAspectRatio ||
                aspectRatio > config.maxAspectRatio
            ) {
                droppedSize++
                continue
            }
            val inExcludedZone = config.excludeZones.any { zone ->
                zone.containsCenter(rect) || zone.overlapRatioOf(rect) >= EXCLUDE_OVERLAP_RATIO
            }
            if (inExcludedZone) {
                droppedZone++
                continue
            }
            if (motionAnalysis != null) {
                val hasMotion = motionAnalysis.ready &&
                    !motionAnalysis.globalShift &&
                    motionAnalysis.changedRatioIn(rect) >= config.motion.minChangedRatio
                if (!hasMotion) {
                    droppedMotion++
                    continue
                }
            }
            kept += box
        }

        if (droppedZone > 0) filteredByZone.addAndGet(droppedZone.toLong())
        if (droppedSize > 0) filteredBySize.addAndGet(droppedSize.toLong())
        if (droppedMotion > 0) filteredByMotion.addAndGet(droppedMotion.toLong())

        val hasDet = kept.isNotEmpty()
        history.addLast(WindowHit(epochMs, hasDet))
        while (history.size > config.confirm.window) {
            history.removeFirst()
        }
        val maxWindowMs = (config.confirm.maxWindowSeconds * 1000.0).roundToInt().toLong()
        while (history.isNotEmpty() && epochMs - history.first().epochMs > maxWindowMs) {
            history.removeFirst()
        }

        val hitCount = history.count { it.hasDetection }
        val confirmed = hasDet && hitCount >= config.confirm.hits
        if (confirmed) {
            confirmedFrames.incrementAndGet()
        }

        val cooldownMs = config.cooldownSeconds * 1000L
        val pastCooldown = lastEmitMs == 0L || epochMs - lastEmitMs >= cooldownMs || epochMs < lastEmitMs
        val emitAlert = confirmed && pastCooldown
        if (emitAlert) {
            lastEmitMs = epochMs
            eventsTriggered.incrementAndGet()
        }

        return FilterOutcome(
            keptBoxes = kept,
            confirmed = confirmed,
            emitAlert = emitAlert,
            droppedByZone = droppedZone,
            droppedBySize = droppedSize,
            droppedByMotion = droppedMotion,
        )
    }

    private companion object {
        const val EXCLUDE_OVERLAP_RATIO = 0.50
    }
}

/** Tracks recent inference durations for median / p95 reporting. */
class LatencyWindow(private val capacity: Int = 120) {
    private val values = DoubleArray(capacity)
    private var count = 0
    private var cursor = 0
    private var last = 0.0

    @Synchronized
    fun record(ms: Double) {
        if (!ms.isFinite() || ms < 0.0) return
        last = ms
        values[cursor] = ms
        cursor = (cursor + 1) % capacity
        if (count < capacity) count++
    }

    @Synchronized
    fun snapshot(): Triple<Double, Double, Double> {
        if (count == 0) return Triple(0.0, 0.0, 0.0)
        val sorted = values.copyOf(count).also { it.sort() }
        val med = sorted[count / 2]
        val p95 = sorted[((count - 1) * 0.95).roundToInt().coerceIn(0, count - 1)]
        return Triple(round2(last), round2(med), round2(p95))
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}

/**
 * Pure RGB24 bounding-box annotator + ffmpeg JPEG writer.
 * Avoids java.awt/fontconfig dependencies so snapshots render identically on minimal Alpine images.
 */
object DetectionAnnotator {

    fun drawBoxes(
        srcRgb: ByteArray,
        width: Int,
        height: Int,
        boxes: List<NodeDetectionBoxDto>,
        thickness: Int = 3,
    ): ByteArray {
        val out = srcRgb.copyOf()
        val sorted = boxes.sortedByDescending { it.score }
        sorted.forEachIndexed { idx, box ->
            val x0 = (box.x0 * width).roundToInt().coerceIn(0, width - 1)
            val y0 = (box.y0 * height).roundToInt().coerceIn(0, height - 1)
            val x1 = (box.x1 * width).roundToInt().coerceIn(x0, width - 1)
            val y1 = (box.y1 * height).roundToInt().coerceIn(y0, height - 1)

            // Dark 1px outer border for contrast on daylight and IR scenes
            strokeRect(out, width, height, (x0 - 1).coerceAtLeast(0), (y0 - 1).coerceAtLeast(0), (x1 + 1).coerceAtMost(width - 1), (y1 + 1).coerceAtMost(height - 1), 1, 15, 23, 42)
            // Primary detection in bright green; secondary detections in lime
            if (idx == 0) {
                strokeRect(out, width, height, x0, y0, x1, y1, thickness, 34, 211, 94)
            } else {
                strokeRect(out, width, height, x0, y0, x1, y1, thickness.coerceAtMost(2), 163, 230, 53)
            }
        }
        return out
    }

    private fun strokeRect(
        rgb: ByteArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        thickness: Int,
        r: Int,
        g: Int,
        b: Int,
    ) {
        val t = thickness.coerceAtLeast(1)
        val rb = r.toByte()
        val gb = g.toByte()
        val bb = b.toByte()
        fun setPixel(x: Int, y: Int) {
            if (x < 0 || x >= w || y < 0 || y >= h) return
            val i = (y * w + x) * 3
            if (i + 2 >= rgb.size) return
            rgb[i] = rb
            rgb[i + 1] = gb
            rgb[i + 2] = bb
        }
        for (k in 0 until t) {
            val top = (y0 + k).coerceIn(0, h - 1)
            val bot = (y1 - k).coerceIn(0, h - 1)
            for (x in x0..x1) {
                setPixel(x, top)
                setPixel(x, bot)
            }
            val left = (x0 + k).coerceIn(0, w - 1)
            val right = (x1 - k).coerceIn(0, w - 1)
            for (y in y0..y1) {
                setPixel(left, y)
                setPixel(right, y)
            }
        }
    }

    fun encodeRgbToJpeg(
        ffmpegBin: String,
        rgb: ByteArray,
        width: Int,
        height: Int,
        targetJpg: File,
    ): Boolean {
        val expectedBytes = width * height * 3
        if (rgb.size < expectedBytes) return false
        targetJpg.parentFile?.mkdirs()
        val tmpOut = File(targetJpg.parentFile, "${targetJpg.name}.tmp.jpg")
        val cmd = listOf(
            ffmpegBin,
            "-y",
            "-loglevel", "error",
            "-f", "rawvideo",
            "-pix_fmt", "rgb24",
            "-s", "${width}x${height}",
            "-i", "pipe:0",
            "-frames:v", "1",
            "-q:v", "4",
            tmpOut.absolutePath,
        )
        return try {
            val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
            runCatching {
                process.outputStream.use { it.write(rgb, 0, expectedBytes) }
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
                if (stderr.isNotBlank()) {
                    LoggerFactory.getLogger(DetectionAnnotator::class.java)
                        .debug("Snapshot encode ffmpeg failed: {}", stderr.trim())
                }
                runCatching { tmpOut.delete() }
                false
            }
        } catch (_: Throwable) {
            runCatching { tmpOut.delete() }
            false
        }
    }
}

/**
 * Parses single-line JSON messages emitted by the `iris-detector` native binary.
 */
object DetectorProtocol {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class RawDetection(
        val x0: Double,
        val y0: Double,
        val x1: Double,
        val y1: Double,
        val score: Double,
        val `class`: Int = 0,
        val topClass: Int = 0,
    )

    @Serializable
    data class Message(
        val type: String,
        val seq: Long = 0L,
        val inferMs: Double = 0.0,
        val detections: List<RawDetection> = emptyList(),
        val message: String = "",
        val status: String = "",
    )

    fun parseLine(line: String): Message? =
        runCatching { json.decodeFromString(Message.serializer(), line) }.getOrNull()

    fun Message.toBoxes(): List<NodeDetectionBoxDto> = detections.map {
        NodeDetectionBoxDto(
            x0 = it.x0.coerceIn(0.0, 1.0),
            y0 = it.y0.coerceIn(0.0, 1.0),
            x1 = it.x1.coerceIn(0.0, 1.0),
            y1 = it.y1.coerceIn(0.0, 1.0),
            score = it.score.coerceIn(0.0, 1.0),
            classId = it.`class`,
            topClass = it.topClass,
        )
    }

    /** Computes the raw RGB24 frame dimensions passed from ffmpeg into iris-detector. */
    fun frameDimensionsFor(config: DetectionConfig): Pair<Int, Int> = when (config.lens) {
        DetectionLens.BOTTOM, DetectionLens.TOP -> {
            val w = config.inputWidth
            val h = ((w * 9.0 / 16.0).roundToInt()).let { if (it % 2 == 1) it + 1 else it }
                .coerceIn(16, config.inputHeight)
            w to h
        }
        DetectionLens.FULL -> config.inputWidth to config.inputHeight
    }

    /** Builds the ffmpeg `-vf` expression matching [config.lens] and [frameDimensionsFor]. */
    fun videoFilterFor(config: DetectionConfig): String {
        val (fw, fh) = frameDimensionsFor(config)
        val fpsText = formatFps(config.fps)
        return when (config.lens) {
            DetectionLens.BOTTOM -> "fps=$fpsText,crop=iw:ih/2:0:ih/2,scale=$fw:$fh"
            DetectionLens.TOP -> "fps=$fpsText,crop=iw:ih/2:0:0,scale=$fw:$fh"
            DetectionLens.FULL ->
                "fps=$fpsText,scale=$fw:$fh:force_original_aspect_ratio=decrease," +
                    "pad=$fw:$fh:(ow-iw)/2:(oh-ih)/2:0x727272"
        }
    }

    fun formatFps(fps: Double): String {
        val rounded = (fps * 100.0).roundToInt() / 100.0
        return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else rounded.toString()
    }
}

/**
 * Supervises a paired `ffmpeg` (H.265 -> raw RGB24) and `iris-detector` (NCNN YOLO) pipeline
 * for a single camera.
 *
 * Key invariants:
 * - [offerVideoUnit] never blocks the live streaming/recording thread.
 * - `iris-detector` stays warm across SD<->HD quality switches; only `ffmpeg` restarts.
 * - Frame pixels and returned bounding boxes are strictly 1:1 synchronized.
 * - When `iris-detector` is slower than `ffmpeg`, older unconsumed frames are dropped so
 *   detection latency never drifts behind live video.
 */
class LocalDetector(
    private val serial: String,
    private val config: DetectionConfig,
    private val ffmpegBin: String,
    private val onDetection: (LocalDetectionEvent) -> Unit,
) {
    private data class VideoPacket(val bytes: ByteArray, val isKey: Boolean)
    private data class FrameSlot(val rgb: ByteArray, val epochMs: Long)

    private val log = LoggerFactory.getLogger("LocalDetector[${serial.takeLast(6)}]")
    private val frameDims = DetectorProtocol.frameDimensionsFor(config)
    private val frameWidth = frameDims.first
    private val frameHeight = frameDims.second
    private val frameBytes = frameWidth * frameHeight * 3
    private val modelName = File(config.modelParam).name.removeSuffix(".ncnn.param").removeSuffix(".param")

    private val filter = DetectionFilter(config)
    private val latency = LatencyWindow()

    private val running = AtomicBoolean(false)
    private val detectorHealthy = AtomicBoolean(false)
    private val streamResetRequested = AtomicBoolean(false)
    private val awaitingKeyframe = AtomicBoolean(true)
    private val framesProcessed = AtomicLong(0L)
    private val framesDropped = AtomicLong(0L)
    private val restarts = AtomicLong(0L)
    private val lastFrameEpochMs = AtomicLong(0L)
    private val lastDetectionEpochMs = AtomicLong(0L)
    private val lastError = AtomicReference("")

    // Bounded HEVC packet queue; cleared & resynced on keyframe if consumer lags.
    private val videoQueue = ArrayBlockingQueue<VideoPacket>(64)
    // Latest raw RGB frame slot waiting for inference (drops stale frames cleanly).
    private val frameLock = ReentrantLock()
    private val frameAvailable = frameLock.newCondition()
    private var pendingFrame: FrameSlot? = null

    @Volatile
    private var ffmpegProc: Process? = null

    @Volatile
    private var detectorProc: Process? = null

    @Volatile
    private var ffmpegThread: Thread? = null

    @Volatile
    private var detectorThread: Thread? = null

    private val tasksetAvailable: Boolean by lazy {
        runCatching {
            val p = ProcessBuilder("which", "taskset").redirectErrorStream(true).start()
            p.inputStream.readBytes()
            p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
        }.getOrDefault(false)
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        log.info(
            "Starting local detector mode={} lens={} model={} {}x{} (frame={}x{}) fps={} conf={} confirm={}/{} cores={}",
            config.mode,
            config.lens,
            modelName,
            config.inputWidth,
            config.inputHeight,
            frameWidth,
            frameHeight,
            config.fps,
            config.confidence,
            config.confirm.hits,
            config.confirm.window,
            config.cpuCores.ifBlank { "auto" },
        )
        detectorThread = thread(name = "iris-det-inf-${serial.takeLast(6)}", isDaemon = true) {
            runDetectorSupervisor()
        }
        ffmpegThread = thread(name = "iris-det-dec-${serial.takeLast(6)}", isDaemon = true) {
            runDecoderSupervisor()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        frameLock.withLock {
            pendingFrame = null
            frameAvailable.signalAll()
        }
        videoQueue.clear()
        destroyProcess(ffmpegProc)
        destroyProcess(detectorProc)
        ffmpegThread?.interrupt()
        detectorThread?.interrupt()
        detectorHealthy.set(false)
    }

    /** Non-blocking enqueue of an Annex-B HEVC frame from the camera worker. */
    fun offerVideoUnit(annexBWithConfigIfKey: ByteArray, isKey: Boolean) {
        if (!running.get() || annexBWithConfigIfKey.isEmpty()) return
        if (awaitingKeyframe.get()) {
            if (!isKey) {
                framesDropped.incrementAndGet()
                return
            }
            awaitingKeyframe.set(false)
        }
        val packet = VideoPacket(annexBWithConfigIfKey, isKey)
        if (!videoQueue.offer(packet)) {
            // Queue is full: drop old packets and wait for the next keyframe to resync cleanly.
            videoQueue.clear()
            if (isKey) {
                awaitingKeyframe.set(false)
                videoQueue.offer(packet)
            } else {
                awaitingKeyframe.set(true)
                framesDropped.incrementAndGet()
            }
        }
    }

    /** Signals an SD<->HD stream switch or reconnect; restarts ffmpeg while keeping iris-detector warm. */
    fun onStreamReset() {
        if (!running.get()) return
        streamResetRequested.set(true)
        awaitingKeyframe.set(true)
        videoQueue.clear()
        filter.resetWindow()
        frameLock.withLock {
            pendingFrame = null
        }
        destroyProcess(ffmpegProc)
    }

    fun isHealthy(): Boolean = running.get() && detectorHealthy.get()

    fun snapshotStats(comparison: DetectionComparisonCounts): NodeDetectionStatsDto {
        val (lastMs, medMs, p95Ms) = latency.snapshot()
        return NodeDetectionStatsDto(
            serial = serial,
            mode = config.mode.name.lowercase(),
            lens = config.lens.name.lowercase(),
            running = isHealthy(),
            model = modelName,
            inputWidth = config.inputWidth,
            inputHeight = config.inputHeight,
            targetFps = config.fps,
            confidenceThreshold = config.confidence,
            framesProcessed = framesProcessed.get(),
            framesDropped = framesDropped.get(),
            rawDetections = filter.rawDetections.get(),
            filteredByZone = filter.filteredByZone.get(),
            filteredBySize = filter.filteredBySize.get(),
            filteredByMotion = filter.filteredByMotion.get(),
            confirmedFrames = filter.confirmedFrames.get(),
            eventsTriggered = filter.eventsTriggered.get(),
            restarts = restarts.get(),
            lastInferMs = lastMs,
            medianInferMs = medMs,
            p95InferMs = p95Ms,
            lastFrameEpochMs = lastFrameEpochMs.get(),
            lastDetectionEpochMs = lastDetectionEpochMs.get(),
            lastError = lastError.get(),
            icseeEvents24h = comparison.icseeEvents,
            localDetections24h = comparison.localDetections,
            matchedIcsee24h = comparison.matchedIcsee,
            localOnly24h = comparison.localOnly,
            icseeOnly24h = comparison.icseeOnly,
        )
    }

    private fun validatePrerequisites(): String? {
        val bin = File(config.detectorBin)
        if (!bin.exists() || !bin.canExecute()) return "detector binary missing or not executable: ${bin.absolutePath}"
        val param = File(config.modelParam)
        if (!param.exists() || !param.isFile) return "model param file missing: ${param.absolutePath}"
        val weights = File(config.modelBin)
        if (!weights.exists() || !weights.isFile) return "model bin file missing: ${weights.absolutePath}"
        return null
    }

    private fun buildDetectorCommand(): List<String> {
        val minConf = minOf(0.20, config.confidence).coerceIn(0.05, 0.90)
        val cmd = mutableListOf<String>()
        if (config.cpuCores.isNotBlank()) {
            if (tasksetAvailable) {
                cmd += listOf("taskset", "-c", config.cpuCores)
            } else {
                log.warn("cpuCores={} configured, but taskset is not available; running unpinned", config.cpuCores)
            }
        }
        cmd += listOf(
            config.detectorBin,
            "--param", config.modelParam,
            "--bin", config.modelBin,
            "--width", config.inputWidth.toString(),
            "--height", config.inputHeight.toString(),
            "--frame-width", frameWidth.toString(),
            "--frame-height", frameHeight.toString(),
            "--threads", config.threads.toString(),
            "--conf", DetectorProtocol.formatFps(minConf),
            "--iou", DetectorProtocol.formatFps(config.nmsIou),
            "--fp16", if (config.fp16) "1" else "0",
        )
        return cmd
    }

    private fun runDetectorSupervisor() {
        var backoffMs = 2_000L
        var firstAttempt = true
        while (running.get()) {
            val missing = validatePrerequisites()
            if (missing != null) {
                detectorHealthy.set(false)
                lastError.set(missing)
                log.error("Local detector disabled until fixed: {}", missing)
                if (!sleepInterruptibly(30_000L)) return
                continue
            }

            if (!firstAttempt) restarts.incrementAndGet()
            firstAttempt = false
            val startedAt = System.currentTimeMillis()
            var proc: Process? = null
            try {
                proc = ProcessBuilder(buildDetectorCommand()).start()
                detectorProc = proc
                val errReader = drainStderrAsync(proc.errorStream, "iris-detector")
                val stdout = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
                val stdin = proc.outputStream

                val readyLine = stdout.readLine()
                    ?: throw IllegalStateException("iris-detector exited before ready handshake")
                val readyMsg = DetectorProtocol.parseLine(readyLine)
                if (readyMsg?.type != "ready") {
                    throw IllegalStateException("Unexpected detector handshake: $readyLine")
                }

                detectorHealthy.set(true)
                lastError.set("")
                backoffMs = 2_000L
                log.info("iris-detector ready: {}", readyLine)

                while (running.get()) {
                    val slot = takeNextFrame() ?: break
                    stdin.write(slot.rgb, 0, frameBytes)
                    stdin.flush()

                    val respLine = stdout.readLine() ?: break
                    val msg = DetectorProtocol.parseLine(respLine) ?: continue
                    if (msg.type == "frame") {
                        handleInferenceResult(msg, slot)
                    } else if (msg.type == "error") {
                        lastError.set(msg.message)
                        log.warn("iris-detector error: {}", msg.message)
                    }
                }
                errReader.interrupt()
            } catch (err: Throwable) {
                if (running.get()) {
                    val msg = err.message ?: err.javaClass.simpleName
                    lastError.set(msg)
                    log.warn("iris-detector crashed/failed ({}); restarting in {} ms", msg, backoffMs)
                }
            } finally {
                detectorHealthy.set(false)
                destroyProcess(proc)
                if (detectorProc === proc) detectorProc = null
            }

            if (!running.get()) break
            if (System.currentTimeMillis() - startedAt > 30_000L) backoffMs = 2_000L
            if (!sleepInterruptibly(backoffMs)) break
            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
        }
    }

    private fun handleInferenceResult(msg: DetectorProtocol.Message, slot: FrameSlot) {
        framesProcessed.incrementAndGet()
        lastFrameEpochMs.set(slot.epochMs)
        latency.record(msg.inferMs)

        val boxes = with(DetectorProtocol) { msg.toBoxes() }
        val outcome = filter.evaluate(boxes, slot.epochMs, slot.rgb, frameWidth, frameHeight)
        if (outcome.confirmed && outcome.keptBoxes.isNotEmpty()) {
            lastDetectionEpochMs.set(slot.epochMs)
            val maxConf = outcome.keptBoxes.maxOf { it.score }
            val rgbCopy = if (config.saveSnapshots && outcome.emitAlert) slot.rgb.copyOf() else null
            runCatching {
                onDetection(
                    LocalDetectionEvent(
                        epochMs = slot.epochMs,
                        lens = config.lens,
                        boxes = outcome.keptBoxes,
                        maxConfidence = maxConf,
                        emitAlert = outcome.emitAlert,
                        rgbFrame = rgbCopy,
                        frameWidth = frameWidth,
                        frameHeight = frameHeight,
                    ),
                )
            }.onFailure { err ->
                log.warn("onDetection handler error: {}", err.message)
            }
        }
    }

    private fun runDecoderSupervisor() {
        var backoffMs = 1_500L
        while (running.get()) {
            // Wait for an HEVC keyframe (with VPS/SPS/PPS) before launching ffmpeg so decoding starts clean.
            val firstKey = waitForKeyframe() ?: break
            streamResetRequested.set(false)

            val vf = DetectorProtocol.videoFilterFor(config)
            val cmd = listOf(
                ffmpegBin,
                "-nostdin",
                "-loglevel", "error",
                "-flags", "low_delay",
                "-f", "hevc",
                "-i", "pipe:0",
                "-vf", vf,
                "-f", "rawvideo",
                "-pix_fmt", "rgb24",
                "pipe:1",
            )

            var proc: Process? = null
            var readerThread: Thread? = null
            try {
                proc = ProcessBuilder(cmd).start()
                ffmpegProc = proc
                val errReader = drainStderrAsync(proc.errorStream, "detector-ffmpeg")
                val out = proc.inputStream
                val stdin = proc.outputStream

                readerThread = thread(name = "iris-det-rgb-${serial.takeLast(6)}", isDaemon = true) {
                    val buf = ByteArray(frameBytes)
                    try {
                        while (running.get() && !streamResetRequested.get()) {
                            readFully(out, buf, frameBytes)
                            val copy = buf.copyOf()
                            submitFrame(FrameSlot(copy, System.currentTimeMillis()))
                        }
                    } catch (_: EOFException) {
                        // Normal EOF on process exit / reset
                    } catch (_: Throwable) {
                        // Pipe closed
                    }
                }

                // Write initial keyframe and stream subsequent packets until reset/close.
                stdin.write(firstKey.bytes)
                stdin.flush()
                backoffMs = 1_500L

                while (running.get() && !streamResetRequested.get() && proc.isAlive) {
                    val pkt = videoQueue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                    stdin.write(pkt.bytes)
                    stdin.flush()
                }
                errReader.interrupt()
            } catch (err: Throwable) {
                if (running.get() && !streamResetRequested.get()) {
                    log.debug("detector ffmpeg loop ended: {}", err.message)
                }
            } finally {
                destroyProcess(proc)
                if (ffmpegProc === proc) ffmpegProc = null
                readerThread?.interrupt()
            }

            if (!running.get()) break
            if (streamResetRequested.getAndSet(false)) {
                continue
            }
            if (!sleepInterruptibly(backoffMs)) break
            backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
        }
    }

    private fun waitForKeyframe(): VideoPacket? {
        while (running.get()) {
            val pkt = try {
                videoQueue.poll(500, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                return null
            } ?: continue
            if (pkt.isKey) return pkt
        }
        return null
    }

    private fun submitFrame(slot: FrameSlot) {
        frameLock.withLock {
            if (pendingFrame != null) {
                framesDropped.incrementAndGet()
            }
            pendingFrame = slot
            frameAvailable.signalAll()
        }
    }

    private fun takeNextFrame(): FrameSlot? {
        frameLock.withLock {
            while (pendingFrame == null && running.get()) {
                try {
                    frameAvailable.await(1_000L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    return null
                }
            }
            val slot = pendingFrame
            pendingFrame = null
            return slot
        }
    }

    private fun drainStderrAsync(stream: InputStream, tag: String): Thread =
        thread(name = "$tag-err-${serial.takeLast(6)}", isDaemon = true) {
            runCatching {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { lines ->
                    for (line in lines) {
                        if (line.isNotBlank()) {
                            log.debug("[{}] {}", tag, line)
                        }
                    }
                }
            }
        }

    private fun sleepInterruptibly(ms: Long): Boolean {
        return try {
            Thread.sleep(ms)
            running.get()
        } catch (_: InterruptedException) {
            false
        }
    }

    companion object {
        private fun readFully(stream: InputStream, buf: ByteArray, length: Int) {
            var offset = 0
            while (offset < length) {
                val got = stream.read(buf, offset, length - offset)
                if (got < 0) throw EOFException()
                offset += got
            }
        }

        private fun destroyProcess(proc: Process?) {
            if (proc == null) return
            runCatching {
                proc.destroy()
                if (!proc.waitFor(1_500, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
    }
}

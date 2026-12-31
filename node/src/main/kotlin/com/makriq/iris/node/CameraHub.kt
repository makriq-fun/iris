package com.makriq.iris.node

import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.ams.AccountSession
import com.makriq.iris.protocol.ams.AmsApi
import com.makriq.iris.protocol.ams.AmsClient
import com.makriq.iris.protocol.ams.AmsRegions
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.ams.LoginOutcome
import com.makriq.iris.protocol.buildClientToken
import com.makriq.iris.protocol.node.NodeCameraDto
import com.makriq.iris.protocol.node.NodeDetectionBoxDto
import com.makriq.iris.protocol.node.NodeDetectionDto
import com.makriq.iris.protocol.node.NodeDetectionStatsDto
import com.makriq.iris.protocol.node.NodeEventDto
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.status.AgentClient
import com.makriq.iris.protocol.status.StatusClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates iCSee account authentication, periodic authcode refresh,
 * and one [CameraWorker] per enabled camera.
 */
class CameraHub(
    private val config: NodeConfig,
    private val db: NodeDatabase,
    private val ams: AmsApi = AmsClient(),
    private val httpClient: OkHttpClient = AmsClient.defaultHttpClient(),
) {
    private val log = LoggerFactory.getLogger(CameraHub::class.java)
    private val statusClient = StatusClient(http = httpClient)
    private val agentClient = AgentClient()
    private val alarmClient = AlarmClient(http = httpClient)
    private val muxer = Mp4Muxer(File(config.storage.dir), config.storage.ffmpegBin)
    private val clientToken = buildClientToken("n_")

    private val authMutex = Mutex()
    private var session: AccountSession? = null
    private var devicesBySerial = ConcurrentHashMap<String, CameraDevice>()
    private var devicesFetchedAtMs: Long = 0L

    private val workers = ConcurrentHashMap<String, CameraWorker>()
    private var refreshJob: Job? = null
    private var hubScope: CoroutineScope? = null

    private val _eventStream = MutableSharedFlow<NodeEventDto>(extraBufferCapacity = 64)
    val eventStream: SharedFlow<NodeEventDto> = _eventStream.asSharedFlow()

    fun start(scope: CoroutineScope) {
        hubScope = scope
        if (config.icsee.login.isBlank() || config.icsee.password.isBlank()) {
            log.warn("iCSee credentials are empty in config; running API without camera workers")
            return
        }
        refreshJob = scope.launch(Dispatchers.IO) {
            var retryDelayMs = 5_000L
            while (isActive) {
                val ok = try {
                    refreshAccountAndWorkers(forceLogin = session == null)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (err: Throwable) {
                    log.error("Account sync error: {}", err.message)
                    false
                }
                if (ok) {
                    retryDelayMs = 5_000L
                    delay(REFRESH_INTERVAL_MS)
                } else {
                    log.warn("Retrying iCSee account sync in {} ms", retryDelayMs)
                    delay(retryDelayMs)
                    retryDelayMs = (retryDelayMs * 2).coerceAtMost(120_000L)
                }
            }
        }
    }

    fun stop() {
        refreshJob?.cancel()
        workers.values.forEach { it.stop() }
        workers.clear()
    }

    fun listCameras(): List<NodeCameraDto> =
        workers.values
            .map { it.statusDto() }
            .sortedBy { it.name.lowercase() }

    fun worker(serial: String): CameraWorker? = workers[serial]

    fun cameraCount(): Int = workers.size

    fun cameraName(serial: String): String =
        workers[serial]?.device?.name
            ?: devicesBySerial[serial]?.name
            ?: serial

    fun toEventDto(row: EventRow): NodeEventDto {
        val dataDir = File(config.storage.dir)
        val hasImg = row.imagePath.isNotBlank() && File(dataDir, row.imagePath).exists()
        val matchingRec = db.findRecordingCovering(row.serial, row.epochMs)
        val offsetSec = if (matchingRec != null) {
            val rawSec = ((row.epochMs - matchingRec.startEpochMs) / 1_000L) - 5L
            val maxSec = (matchingRec.durationSeconds - 2).coerceAtLeast(0).toLong()
            rawSec.coerceIn(0L, maxSec).toInt()
        } else {
            0
        }
        return NodeEventDto(
            id = row.id,
            serial = row.serial,
            timeText = row.timeText,
            kind = row.kind,
            rawEvent = row.rawEvent,
            channel = row.channel,
            hasImage = hasImg,
            imagePath = if (hasImg) "/api/v1/events/${row.id}/image" else "",
            epochMs = row.epochMs,
            cameraName = cameraName(row.serial),
            recordingId = matchingRec?.id,
            recordingOffsetSeconds = offsetSec,
            source = row.source,
            confidence = if (row.confidence > 0.0) row.confidence else null,
        )
    }

    fun toDetectionDto(row: LocalDetectionRow): NodeDetectionDto {
        val dataDir = File(config.storage.dir)
        val hasImg = row.imagePath.isNotBlank() && File(dataDir, row.imagePath).exists()
        val matchingRec = db.findRecordingCovering(row.serial, row.epochMs)
        val offsetSec = if (matchingRec != null) {
            val rawSec = ((row.epochMs - matchingRec.startEpochMs) / 1_000L) - 5L
            val maxSec = (matchingRec.durationSeconds - 2).coerceAtLeast(0).toLong()
            rawSec.coerceIn(0L, maxSec).toInt()
        } else {
            0
        }
        val boxes = runCatching {
            DET_JSON.decodeFromString(ListSerializer(NodeDetectionBoxDto.serializer()), row.boxesJson)
        }.getOrDefault(emptyList())
        return NodeDetectionDto(
            id = row.id,
            serial = row.serial,
            timeText = row.timeText,
            epochMs = row.epochMs,
            mode = row.mode,
            lens = row.lens,
            confidence = row.confidence,
            boxCount = row.boxCount,
            boxes = boxes,
            hasImage = hasImg,
            imagePath = if (hasImg) "/api/v1/detections/${row.id}/image" else "",
            matchedIcseeEventId = row.matchedIcseeEventId,
            eventId = row.eventId,
            recordingId = matchingRec?.id,
            recordingOffsetSeconds = offsetSec,
            cameraName = cameraName(row.serial),
        )
    }

    fun detectionStats(serial: String): NodeDetectionStatsDto? {
        val worker = workers[serial]
        if (worker != null) return worker.detectionStatsDto()
        val detCfg = config.effectiveDetection(serial)
        val comparison = db.detectionComparisonCounts(
            serial = serial,
            sinceEpochMs = System.currentTimeMillis() - 86_400_000L,
            matchWindowMs = detCfg.matchWindowSeconds * 1_000L,
        )
        return NodeDetectionStatsDto(
            serial = serial,
            mode = detCfg.mode.name.lowercase(),
            lens = detCfg.lens.name.lowercase(),
            running = false,
            model = File(detCfg.modelParam).name.removeSuffix(".ncnn.param").removeSuffix(".param"),
            inputWidth = detCfg.inputWidth,
            inputHeight = detCfg.inputHeight,
            targetFps = detCfg.fps,
            confidenceThreshold = detCfg.confidence,
            icseeEvents24h = comparison.icseeEvents,
            localDetections24h = comparison.localDetections,
            matchedIcsee24h = comparison.matchedIcsee,
            localOnly24h = comparison.localOnly,
            icseeOnly24h = comparison.icseeOnly,
        )
    }

    internal fun publishEvent(row: EventRow) {
        _eventStream.tryEmit(toEventDto(row))
    }

    fun sendPtz(serial: String, direction: PtzDirection, step: Int, start: Boolean): Boolean =
        workers[serial]?.sendPtz(direction, step, start) ?: false

    fun previewFile(serial: String): File? =
        workers[serial]?.previewFile()?.takeIf { it.exists() && it.length() > 0L }

    suspend fun ensureFreshDevice(serial: String, force: Boolean): CameraDevice? {
        val now = System.currentTimeMillis()
        if (force || now - devicesFetchedAtMs > CODES_TTL_MS || session == null) {
            refreshAccountAndWorkers(forceLogin = session?.isExpired(now / 1000) == true)
        }
        return devicesBySerial[serial]
    }

    private suspend fun refreshAccountAndWorkers(forceLogin: Boolean): Boolean = authMutex.withLock {
        val nowSec = System.currentTimeMillis() / 1000
        val needsLogin = forceLogin ||
            session == null ||
            (session!!.expiresAtEpochSeconds > 0 && session!!.expiresAtEpochSeconds - nowSec < SESSION_RENEW_WINDOW_SEC)

        if (needsLogin) {
            val regions = if (config.icsee.region.equals("auto", ignoreCase = true) || config.icsee.region.isBlank()) {
                AmsRegions.all
            } else {
                listOfNotNull(AmsRegions.byId(config.icsee.region)).ifEmpty { AmsRegions.all }
            }
            val iso = if (config.icsee.region.equals("auto", ignoreCase = true)) "" else regions.first().defaultIso
            when (val outcome = ams.login(config.icsee.login, config.icsee.password, iso, regions)) {
                is LoginOutcome.Success -> {
                    session = outcome.session
                    log.info("Signed in to iCSee (region={})", outcome.session.regionId)
                }
                is LoginOutcome.Rejected -> {
                    log.error("iCSee login rejected (code={}): {}", outcome.code, outcome.message)
                    return false
                }
                is LoginOutcome.UnknownAccount -> {
                    log.error("iCSee account not found in configured regions")
                    return false
                }
                is LoginOutcome.Failed -> {
                    log.warn("iCSee login transport failure: {} ({})", outcome.reason, outcome.cause?.toString() ?: "no cause")
                    return false
                }
            }
        }

        val activeSession = session ?: return false
        val fetched = runCatching { ams.devices(activeSession) }.getOrElse { err ->
            log.warn("Failed to fetch iCSee devices: {}", err.message)
            session = null // force re-login next attempt
            return false
        }
        devicesFetchedAtMs = System.currentTimeMillis()
        val eligible = fetched.filter { config.includesCamera(it.serial) }
        log.info("Loaded {} cameras from iCSee ({} enabled in config)", fetched.size, eligible.size)

        val scope = hubScope ?: return true
        for (cam in eligible) {
            devicesBySerial[cam.serial] = cam
            val existing = workers[cam.serial]
            if (existing != null) {
                existing.device = cam
            } else {
                val worker = CameraWorker(
                    device = cam,
                    config = config,
                    db = db,
                    muxer = muxer,
                    statusClient = statusClient,
                    agentClient = agentClient,
                    alarmClient = alarmClient,
                    httpClient = httpClient,
                    clientToken = clientToken,
                    ensureFreshDevice = { s, f -> ensureFreshDevice(s, f) },
                    onNewEvent = { row -> publishEvent(row) },
                )
                workers[cam.serial] = worker
                worker.start(scope)
            }
        }
        return true
    }

    private companion object {
        val DET_JSON = Json { ignoreUnknownKeys = true }
        const val CODES_TTL_MS = 4L * 60 * 60 * 1_000
        const val REFRESH_INTERVAL_MS = 3L * 60 * 60 * 1_000
        const val SESSION_RENEW_WINDOW_SEC = 24L * 60 * 60
    }
}

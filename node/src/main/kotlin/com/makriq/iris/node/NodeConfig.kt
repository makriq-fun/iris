package com.makriq.iris.node

import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.ZoneId

@Serializable
enum class RecordingMode {
    @SerialName("continuous")
    CONTINUOUS,

    @SerialName("motion")
    MOTION,

    @SerialName("sd_continuous_hd_motion")
    SD_CONTINUOUS_HD_MOTION,

    @SerialName("sd_sync")
    SD_SYNC,

    @SerialName("off")
    OFF,
}

@Serializable
data class TlsConfig(
    val enabled: Boolean = true,
    val keystorePath: String = "/data/tls/node.p12",
    val keystorePassword: String = "iris-node-tls",
    val sanHosts: List<String> = emptyList(),
)

@Serializable
data class ServerConfig(
    val host: String = "0.0.0.0",
    val port: Int = 8443,
    val publicUrl: String = "",
    val timezone: String = "",
    val tls: TlsConfig = TlsConfig(),
)

@Serializable
data class IcseeConfig(
    val login: String = "",
    val password: String = "",
    val region: String = "auto",
)

@Serializable
data class StorageConfig(
    val dir: String = "/data",
    val maxGb: Double = 40.0,
    val retentionDays: Int = 14,
    val segmentMinutes: Int = 5,
    val ffmpegBin: String = "ffmpeg",
) {
    val maxBytes: Long get() = (maxGb * 1024.0 * 1024.0 * 1024.0).toLong().coerceAtLeast(128L * 1024 * 1024)
}

@Serializable
data class MotionConfig(
    val eventKinds: List<String> = listOf(
        "HUMAN",
        "MOTION",
        "VEHICLE",
        "DOORBELL",
        "PET",
        "LINE_CROSS",
        "AREA_INTRUSION",
        "FACE",
    ),
    val preBufferSeconds: Int = 12,
    val postBufferSeconds: Int = 20,
    /**
     * - `true` (Option A): keep HD stream in RAM ring buffer (zero disk writes while idle,
     *   captures pre-motion frames so nothing is missed, instant Live startup).
     * - `false` (Option B): stay disconnected while idle (zero video bandwidth),
     *   connect in HD on-demand when an alarm event arrives.
     */
    val keepStreamAlive: Boolean = true,
    val maxClipSeconds: Int = 300,
) {
    fun matches(kind: EventKind): Boolean {
        if (eventKinds.isEmpty()) return true
        return eventKinds.any { it.equals(kind.name, ignoreCase = true) }
    }
}

@Serializable
data class EventsSyncConfig(
    val enabled: Boolean = true,
    val pollIntervalSeconds: Int = 5,
)

@Serializable
enum class DetectionMode {
    @SerialName("icsee")
    ICSEE,

    @SerialName("compare")
    COMPARE,

    @SerialName("local")
    LOCAL,
}

@Serializable
enum class DetectionLens {
    @SerialName("bottom")
    BOTTOM,

    @SerialName("top")
    TOP,

    @SerialName("full")
    FULL,
}

@Serializable
data class NormalizedRect(
    val x0: Double = 0.0,
    val y0: Double = 0.0,
    val x1: Double = 1.0,
    val y1: Double = 1.0,
) {
    fun isValid(): Boolean =
        x0.isFinite() && y0.isFinite() && x1.isFinite() && y1.isFinite() && x1 > x0 && y1 > y0

    fun centerX(): Double = (x0 + x1) * 0.5
    fun centerY(): Double = (y0 + y1) * 0.5

    fun containsCenter(other: NormalizedRect): Boolean =
        other.centerX() in x0..x1 && other.centerY() in y0..y1

    fun overlapRatioOf(other: NormalizedRect): Double {
        val otherArea = ((other.x1 - other.x0).coerceAtLeast(0.0)) * ((other.y1 - other.y0).coerceAtLeast(0.0))
        if (otherArea <= 0.0) return 0.0
        val ix0 = maxOf(x0, other.x0)
        val iy0 = maxOf(y0, other.y0)
        val ix1 = minOf(x1, other.x1)
        val iy1 = minOf(y1, other.y1)
        val inter = (ix1 - ix0).coerceAtLeast(0.0) * (iy1 - iy0).coerceAtLeast(0.0)
        return inter / otherArea
    }
}

@Serializable
data class DetectionConfirmConfig(
    val hits: Int = 2,
    val window: Int = 3,
    val maxWindowSeconds: Double = 4.0,
)

@Serializable
data class DetectionMotionConfig(
    val enabled: Boolean = true,
    val pixelThreshold: Int = 14,
    val minChangedRatio: Double = 0.08,
    val maxGlobalChangedRatio: Double = 0.60,
    val backgroundAlpha: Double = 0.04,
)

@Serializable
data class CameraDetectionOverride(
    val mode: DetectionMode? = null,
    val lens: DetectionLens? = null,
    val fps: Double? = null,
    val inputWidth: Int? = null,
    val inputHeight: Int? = null,
    val confidence: Double? = null,
    val nmsIou: Double? = null,
    val confirm: DetectionConfirmConfig? = null,
    val motion: DetectionMotionConfig? = null,
    val cooldownSeconds: Int? = null,
    val minBoxHeight: Double? = null,
    val maxBoxHeight: Double? = null,
    val minBoxWidth: Double? = null,
    val minBoxArea: Double? = null,
    val minAspectRatio: Double? = null,
    val maxAspectRatio: Double? = null,
    val excludeZones: List<NormalizedRect>? = null,
    val threads: Int? = null,
    val cpuCores: String? = null,
    val fp16: Boolean? = null,
    val modelParam: String? = null,
    val modelBin: String? = null,
    val saveSnapshots: Boolean? = null,
    val annotateSnapshots: Boolean? = null,
    val requirePersonTopClass: Boolean? = null,
    val matchWindowSeconds: Int? = null,
)

@Serializable
data class DetectionConfig(
    val mode: DetectionMode = DetectionMode.ICSEE,
    val detectorBin: String = "/opt/iris-node/bin/iris-detector",
    val modelParam: String = "/opt/iris-node/models/yolov8n.ncnn.param",
    val modelBin: String = "/opt/iris-node/models/yolov8n.ncnn.bin",
    val lens: DetectionLens = DetectionLens.BOTTOM,
    val fps: Double = 2.0,
    val inputWidth: Int = 640,
    val inputHeight: Int = 384,
    val confidence: Double = 0.40,
    val nmsIou: Double = 0.45,
    val confirm: DetectionConfirmConfig = DetectionConfirmConfig(),
    val motion: DetectionMotionConfig = DetectionMotionConfig(),
    val cooldownSeconds: Int = 30,
    val minBoxHeight: Double = 0.04,
    val maxBoxHeight: Double = 0.98,
    val minBoxWidth: Double = 0.025,
    val minBoxArea: Double = 0.0008,
    // Normalized w/h bounds (e.g. on 640x360, standing person ≈ 0.12..0.58)
    val minAspectRatio: Double = 0.08,
    val maxAspectRatio: Double = 0.75,
    val excludeZones: List<NormalizedRect> = emptyList(),
    val threads: Int = 2,
    val cpuCores: String = "",
    val fp16: Boolean = true,
    val saveSnapshots: Boolean = true,
    val annotateSnapshots: Boolean = true,
    val requirePersonTopClass: Boolean = false,
    val matchWindowSeconds: Int = 30,
) {
    fun withOverride(ov: CameraDetectionOverride?): DetectionConfig {
        if (ov == null) return normalized()
        return copy(
            mode = ov.mode ?: mode,
            modelParam = ov.modelParam ?: modelParam,
            modelBin = ov.modelBin ?: modelBin,
            lens = ov.lens ?: lens,
            fps = ov.fps ?: fps,
            inputWidth = ov.inputWidth ?: inputWidth,
            inputHeight = ov.inputHeight ?: inputHeight,
            confidence = ov.confidence ?: confidence,
            nmsIou = ov.nmsIou ?: nmsIou,
            confirm = ov.confirm ?: confirm,
            motion = ov.motion ?: motion,
            cooldownSeconds = ov.cooldownSeconds ?: cooldownSeconds,
            minBoxHeight = ov.minBoxHeight ?: minBoxHeight,
            maxBoxHeight = ov.maxBoxHeight ?: maxBoxHeight,
            minBoxWidth = ov.minBoxWidth ?: minBoxWidth,
            minBoxArea = ov.minBoxArea ?: minBoxArea,
            minAspectRatio = ov.minAspectRatio ?: minAspectRatio,
            maxAspectRatio = ov.maxAspectRatio ?: maxAspectRatio,
            excludeZones = ov.excludeZones ?: excludeZones,
            threads = ov.threads ?: threads,
            cpuCores = ov.cpuCores ?: cpuCores,
            fp16 = ov.fp16 ?: fp16,
            saveSnapshots = ov.saveSnapshots ?: saveSnapshots,
            annotateSnapshots = ov.annotateSnapshots ?: annotateSnapshots,
            requirePersonTopClass = ov.requirePersonTopClass ?: requirePersonTopClass,
            matchWindowSeconds = ov.matchWindowSeconds ?: matchWindowSeconds,
        ).normalized()
    }

    fun normalized(): DetectionConfig {
        val safeW = roundToMultipleOf32(inputWidth.coerceIn(160, 1280))
        val safeH = roundToMultipleOf32(inputHeight.coerceIn(160, 1280))
        val safeWindow = confirm.window.coerceIn(1, 20)
        val safeHits = confirm.hits.coerceIn(1, safeWindow)
        val safeCores = cpuCores.trim().takeIf { CPUSET_REGEX.matches(it) }.orEmpty()
        return copy(
            fps = fps.coerceIn(0.2, 10.0),
            inputWidth = safeW,
            inputHeight = safeH,
            confidence = confidence.coerceIn(0.05, 0.99),
            nmsIou = nmsIou.coerceIn(0.1, 0.95),
            confirm = DetectionConfirmConfig(
                hits = safeHits,
                window = safeWindow,
                maxWindowSeconds = confirm.maxWindowSeconds.coerceIn(0.5, 60.0),
            ),
            motion = DetectionMotionConfig(
                enabled = motion.enabled,
                pixelThreshold = motion.pixelThreshold.coerceIn(3, 80),
                minChangedRatio = motion.minChangedRatio.coerceIn(0.0, 1.0),
                maxGlobalChangedRatio = motion.maxGlobalChangedRatio.coerceIn(0.1, 1.0),
                backgroundAlpha = motion.backgroundAlpha.coerceIn(0.005, 0.5),
            ),
            cooldownSeconds = cooldownSeconds.coerceIn(5, 600),
            minBoxHeight = minBoxHeight.coerceIn(0.0, 0.9),
            maxBoxHeight = maxBoxHeight.coerceIn(0.1, 1.0),
            minBoxWidth = minBoxWidth.coerceIn(0.0, 0.9),
            minBoxArea = minBoxArea.coerceIn(0.0, 0.5),
            minAspectRatio = minAspectRatio.coerceIn(0.0, 5.0),
            maxAspectRatio = maxAspectRatio.coerceIn(0.1, 10.0),
            excludeZones = excludeZones.filter { it.isValid() },
            threads = threads.coerceIn(1, 16),
            cpuCores = safeCores,
            matchWindowSeconds = matchWindowSeconds.coerceIn(5, 300),
        )
    }

    companion object {
        private val CPUSET_REGEX = Regex("^[0-9]+([,-][0-9]+)*$")

        private fun roundToMultipleOf32(v: Int): Int = ((v + 16) / 32) * 32
    }
}

@Serializable
data class CameraOverride(
    val mode: RecordingMode? = null,
    val quality: String? = null,
    val keepStreamAlive: Boolean? = null,
    val detection: CameraDetectionOverride? = null,
)

@Serializable
data class CamerasConfig(
    val only: List<String> = emptyList(),
    val overrides: Map<String, CameraOverride> = emptyMap(),
)

@Serializable
data class RecordingConfig(
    val mode: RecordingMode = RecordingMode.SD_CONTINUOUS_HD_MOTION,
    val quality: String = "HD",
    val events: EventsSyncConfig = EventsSyncConfig(),
    val sdSyncIntervalMinutes: Int = 10,
    val motion: MotionConfig = MotionConfig(),
    // Legacy fields kept readable/writable for programmatic construction & backwards compatibility
    val syncEvents: Boolean? = null,
    val eventPollIntervalSeconds: Int? = null,
    val cameras: List<String> = emptyList(),
    val overrides: Map<String, CameraOverride> = emptyMap(),
) {
    val effectiveSyncEvents: Boolean get() = syncEvents ?: events.enabled
    val effectiveEventPollIntervalSeconds: Int get() = eventPollIntervalSeconds ?: events.pollIntervalSeconds

    fun effectiveMode(serial: String, camerasConfig: CamerasConfig = CamerasConfig()): RecordingMode =
        camerasConfig.overrides[serial]?.mode ?: overrides[serial]?.mode ?: mode

    fun effectiveQuality(serial: String, camerasConfig: CamerasConfig = CamerasConfig()): StreamQuality {
        val raw = camerasConfig.overrides[serial]?.quality ?: overrides[serial]?.quality ?: quality
        return if (raw.equals("SD", ignoreCase = true)) StreamQuality.SD else StreamQuality.HD
    }

    fun effectiveKeepStreamAlive(serial: String, camerasConfig: CamerasConfig = CamerasConfig()): Boolean =
        camerasConfig.overrides[serial]?.keepStreamAlive
            ?: overrides[serial]?.keepStreamAlive
            ?: motion.keepStreamAlive

    fun includesCamera(serial: String, camerasConfig: CamerasConfig = CamerasConfig()): Boolean {
        val allowList = camerasConfig.only.ifEmpty { cameras }
        return allowList.isEmpty() || allowList.any { it.equals(serial, ignoreCase = true) }
    }
}

/**
 * Clean v2 configuration for Iris Node (`server`, `icsee`, `storage`, `recording`, `cameras`),
 * with transparent backwards-compatible loading of v1 flat configs (`listenHost`, `listenPort`,
 * `publicUrl`, top-level `tls`, `recording.cameras`, `recording.overrides`, etc.).
 */
@Serializable
data class NodeConfig(
    val server: ServerConfig = ServerConfig(),
    val icsee: IcseeConfig = IcseeConfig(),
    val storage: StorageConfig = StorageConfig(),
    val recording: RecordingConfig = RecordingConfig(),
    val detection: DetectionConfig = DetectionConfig(),
    val cameras: CamerasConfig = CamerasConfig(),
) {
    val listenHost: String get() = server.host
    val listenPort: Int get() = server.port
    val publicUrl: String get() = server.publicUrl
    val tls: TlsConfig get() = server.tls

    fun effectiveMode(serial: String): RecordingMode = recording.effectiveMode(serial, cameras)
    fun effectiveQuality(serial: String): StreamQuality = recording.effectiveQuality(serial, cameras)
    fun effectiveKeepStreamAlive(serial: String): Boolean = recording.effectiveKeepStreamAlive(serial, cameras)
    fun includesCamera(serial: String): Boolean = recording.includesCamera(serial, cameras)
    fun effectiveDetection(serial: String): DetectionConfig {
        val ov = cameras.overrides[serial]?.detection ?: recording.overrides[serial]?.detection
        return detection.withOverride(ov)
    }

    fun resolvedZoneId(): ZoneId {
        val raw = server.timezone.trim()
        if (raw.isNotEmpty()) {
            runCatching { return ZoneId.of(raw) }
        }
        return ZoneId.systemDefault()
    }

    fun resolvedPublicUrl(): String {
        if (server.publicUrl.isNotBlank()) return server.publicUrl.trim().trimEnd('/')
        val scheme = if (server.tls.enabled) "https" else "http"
        val host = if (server.host == "0.0.0.0" || server.host == "::") "YOUR_SERVER_IP" else server.host
        return "$scheme://$host:${server.port}"
    }

    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            prettyPrint = true
        }

        private val decodeJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun load(file: File): NodeConfig {
            require(file.exists()) { "Config file not found: ${file.absolutePath}" }
            return parse(file.readText(Charsets.UTF_8)).withEnvOverrides()
        }

        fun parse(rawText: String): NodeConfig {
            val root = decodeJson.parseToJsonElement(rawText).jsonObject
            val base = decodeJson.decodeFromJsonElement(serializer(), root)

            // Backwards compatibility with v1 flat server/tls keys if `server` block wasn't used
            val hasServerObj = root["server"] is JsonObject
            val legacyHost = (root["listenHost"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            val legacyPort = (root["listenPort"] as? JsonPrimitive)?.intOrNull
            val legacyPublicUrl = (root["publicUrl"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            val legacyTls = (root["tls"] as? JsonObject)?.let {
                decodeJson.decodeFromJsonElement(TlsConfig.serializer(), it)
            }

            val mergedServer = if (hasServerObj) {
                base.server
            } else {
                base.server.copy(
                    host = legacyHost ?: base.server.host,
                    port = legacyPort ?: base.server.port,
                    publicUrl = legacyPublicUrl ?: base.server.publicUrl,
                    tls = legacyTls ?: base.server.tls,
                )
            }

            // Merge legacy recording.syncEvents / eventPollIntervalSeconds / cameras / overrides
            val recObj = root["recording"] as? JsonObject
            val legacySync = (recObj?.get("syncEvents") as? JsonPrimitive)?.booleanOrNull
            val legacyPoll = (recObj?.get("eventPollIntervalSeconds") as? JsonPrimitive)?.intOrNull
            val mergedRecording = base.recording.copy(
                events = EventsSyncConfig(
                    enabled = legacySync ?: base.recording.events.enabled,
                    pollIntervalSeconds = legacyPoll ?: base.recording.events.pollIntervalSeconds,
                ),
                syncEvents = null,
                eventPollIntervalSeconds = null,
            )

            val mergedCameras = CamerasConfig(
                only = base.cameras.only.ifEmpty { base.recording.cameras },
                overrides = if (base.cameras.overrides.isNotEmpty()) {
                    base.recording.overrides + base.cameras.overrides
                } else {
                    base.recording.overrides
                },
            )

            return base.copy(
                server = mergedServer,
                recording = mergedRecording.copy(cameras = emptyList(), overrides = emptyMap()),
                cameras = mergedCameras,
            )
        }

        fun sample(): NodeConfig = NodeConfig(
            server = ServerConfig(
                port = 8443,
                publicUrl = "https://YOUR_VPS_IP:8443",
                timezone = "Europe/Moscow",
                tls = TlsConfig(enabled = true, sanHosts = listOf("YOUR_VPS_IP")),
            ),
            icsee = IcseeConfig(
                login = "user@example.com",
                password = "your-icsee-password",
                region = "auto",
            ),
            storage = StorageConfig(
                maxGb = 40.0,
                retentionDays = 14,
                segmentMinutes = 5,
            ),
            recording = RecordingConfig(
                mode = RecordingMode.SD_CONTINUOUS_HD_MOTION,
                quality = "HD",
            ),
        )
    }

    private fun withEnvOverrides(): NodeConfig {
        val envLogin = System.getenv("IRIS_ICSEE_LOGIN")?.takeIf { it.isNotBlank() }
        val envPass = System.getenv("IRIS_ICSEE_PASSWORD")?.takeIf { it.isNotBlank() }
        val envRegion = System.getenv("IRIS_ICSEE_REGION")?.takeIf { it.isNotBlank() }
        val envPublicUrl = System.getenv("IRIS_PUBLIC_URL")?.takeIf { it.isNotBlank() }
        val envDataDir = System.getenv("IRIS_DATA_DIR")?.takeIf { it.isNotBlank() }
        val envTz = System.getenv("IRIS_TIMEZONE")?.takeIf { it.isNotBlank() }
        return copy(
            server = server.copy(
                publicUrl = envPublicUrl ?: server.publicUrl,
                timezone = envTz ?: server.timezone,
            ),
            icsee = icsee.copy(
                login = envLogin ?: icsee.login,
                password = envPass ?: icsee.password,
                region = envRegion ?: icsee.region,
            ),
            storage = storage.copy(
                dir = envDataDir ?: storage.dir,
            ),
        )
    }
}

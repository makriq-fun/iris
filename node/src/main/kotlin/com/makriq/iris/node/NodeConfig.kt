package com.makriq.iris.node

import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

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
data class CameraOverride(
    val mode: RecordingMode? = null,
    val quality: String? = null,
    val keepStreamAlive: Boolean? = null,
)

@Serializable
data class RecordingConfig(
    val mode: RecordingMode = RecordingMode.CONTINUOUS,
    val quality: String = "HD",
    val syncEvents: Boolean = true,
    val eventPollIntervalSeconds: Int = 5,
    val sdSyncIntervalMinutes: Int = 10,
    val motion: MotionConfig = MotionConfig(),
    val cameras: List<String> = emptyList(),
    val overrides: Map<String, CameraOverride> = emptyMap(),
) {
    fun effectiveMode(serial: String): RecordingMode = overrides[serial]?.mode ?: mode

    fun effectiveQuality(serial: String): StreamQuality {
        val raw = overrides[serial]?.quality ?: quality
        return if (raw.equals("SD", ignoreCase = true)) StreamQuality.SD else StreamQuality.HD
    }

    fun effectiveKeepStreamAlive(serial: String): Boolean =
        overrides[serial]?.keepStreamAlive ?: motion.keepStreamAlive

    fun includesCamera(serial: String): Boolean =
        cameras.isEmpty() || cameras.any { it.equals(serial, ignoreCase = true) }
}

@Serializable
data class NodeConfig(
    val listenHost: String = "0.0.0.0",
    val listenPort: Int = 8443,
    val publicUrl: String = "",
    val tls: TlsConfig = TlsConfig(),
    val icsee: IcseeConfig = IcseeConfig(),
    val storage: StorageConfig = StorageConfig(),
    val recording: RecordingConfig = RecordingConfig(),
) {
    fun resolvedPublicUrl(): String {
        if (publicUrl.isNotBlank()) return publicUrl.trim().trimEnd('/')
        val scheme = if (tls.enabled) "https" else "http"
        val host = if (listenHost == "0.0.0.0" || listenHost == "::") "YOUR_SERVER_IP" else listenHost
        return "$scheme://$host:$listenPort"
    }

    companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        fun load(file: File): NodeConfig {
            require(file.exists()) { "Config file not found: ${file.absolutePath}" }
            val loaded = json.decodeFromString(serializer(), file.readText(Charsets.UTF_8))
            return loaded.withEnvOverrides()
        }

        fun sample(): NodeConfig = NodeConfig(
            icsee = IcseeConfig(
                login = "user@example.com",
                password = "your-icsee-password",
                region = "auto",
            ),
        )
    }

    private fun withEnvOverrides(): NodeConfig {
        val envLogin = System.getenv("IRIS_ICSEE_LOGIN")?.takeIf { it.isNotBlank() }
        val envPass = System.getenv("IRIS_ICSEE_PASSWORD")?.takeIf { it.isNotBlank() }
        val envRegion = System.getenv("IRIS_ICSEE_REGION")?.takeIf { it.isNotBlank() }
        val envPublicUrl = System.getenv("IRIS_PUBLIC_URL")?.takeIf { it.isNotBlank() }
        val envDataDir = System.getenv("IRIS_DATA_DIR")?.takeIf { it.isNotBlank() }
        return copy(
            publicUrl = envPublicUrl ?: publicUrl,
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

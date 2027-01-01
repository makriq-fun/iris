package com.makriq.iris.protocol.node

import kotlinx.serialization.Serializable

@Serializable
data class NodeInfoResponse(
    val version: String,
    val tokenName: String,
    val uptimeSeconds: Long,
    val storageUsedBytes: Long,
    val storageLimitBytes: Long,
    val storageFreeBytes: Long,
    val recordingCount: Int,
    val cameraCount: Int,
    val pinnedRecordingCount: Int = 0,
    val timezone: String = "",
)

@Serializable
data class NodeCameraDto(
    val serial: String,
    val name: String,
    val shared: Boolean = false,
    val online: Boolean = false,
    val recordingMode: String = "continuous",
    val recordingActive: Boolean = false,
    val quality: String = "HD",
    val hasPreview: Boolean = false,
    val lastFrameEpochMs: Long = 0L,
    val detectionMode: String = "icsee",
    val detectionActive: Boolean = false,
)

@Serializable
data class NodeRecordingDto(
    val id: String,
    val serial: String,
    val startTime: String,
    val endTime: String,
    val durationSeconds: Int,
    val sizeBytes: Long,
    val triggerKind: String = "continuous",
    val source: String = "node",
    val fileName: String = "",
    val startEpochMs: Long = 0L,
    val pinned: Boolean = false,
)

@Serializable
data class NodeRecordingDayDto(
    val date: String,
    val count: Int,
    val pinnedCount: Int = 0,
)

@Serializable
data class NodePinRequest(
    val pinned: Boolean,
)

@Serializable
data class NodePinResponse(
    val id: String,
    val pinned: Boolean,
)

@Serializable
data class NodeEventDto(
    val id: String,
    val serial: String,
    val timeText: String,
    val kind: String,
    val rawEvent: String,
    val channel: Int = 0,
    val hasImage: Boolean = false,
    val imagePath: String = "",
    val epochMs: Long = 0L,
    val cameraName: String = "",
    val recordingId: String? = null,
    val recordingOffsetSeconds: Int = 0,
    val source: String = "icsee",
    val confidence: Double? = null,
)

@Serializable
data class NodeDetectionBoxDto(
    val x0: Double,
    val y0: Double,
    val x1: Double,
    val y1: Double,
    val score: Double,
    val classId: Int = 0,
    val topClass: Int = 0,
)

@Serializable
data class NodeDetectionDto(
    val id: String,
    val serial: String,
    val timeText: String,
    val epochMs: Long,
    val mode: String,
    val lens: String,
    val confidence: Double,
    val boxCount: Int,
    val boxes: List<NodeDetectionBoxDto> = emptyList(),
    val hasImage: Boolean = false,
    val imagePath: String = "",
    val matchedIcseeEventId: String? = null,
    val eventId: String? = null,
    val recordingId: String? = null,
    val recordingOffsetSeconds: Int = 0,
    val cameraName: String = "",
)

@Serializable
data class NodeDetectionStatsDto(
    val serial: String,
    val mode: String,
    val lens: String,
    val running: Boolean,
    val model: String = "",
    val inputWidth: Int = 0,
    val inputHeight: Int = 0,
    val targetFps: Double = 0.0,
    val confidenceThreshold: Double = 0.0,
    val framesProcessed: Long = 0L,
    val framesDropped: Long = 0L,
    val rawDetections: Long = 0L,
    val filteredByZone: Long = 0L,
    val filteredBySize: Long = 0L,
    val filteredByMotion: Long = 0L,
    val confirmedFrames: Long = 0L,
    val eventsTriggered: Long = 0L,
    val restarts: Long = 0L,
    val lastInferMs: Double = 0.0,
    val medianInferMs: Double = 0.0,
    val p95InferMs: Double = 0.0,
    val lastFrameEpochMs: Long = 0L,
    val lastDetectionEpochMs: Long = 0L,
    val lastError: String = "",
    val icseeEvents24h: Int = 0,
    val localDetections24h: Int = 0,
    val matchedIcsee24h: Int = 0,
    val localOnly24h: Int = 0,
    val icseeOnly24h: Int = 0,
)

@Serializable
data class NodeLiveMeta(
    val quality: String,
    val recordingMode: String = "",
    val qualityLocked: Boolean = false,
)

@Serializable
data class NodeLiveCommand(
    val quality: String,
)

@Serializable
data class NodePtzRequest(
    val direction: String,
    val step: Int = 3,
    val start: Boolean,
)

@Serializable
data class NodeErrorResponse(
    val error: String,
)

/**
 * Minimal binary framing for `/api/v1/cameras/{serial}/live` WebSocket messages.
 * Format: `[1-byte frame type][raw payload]`.
 */
object NodeLiveFrame {
    const val TYPE_VIDEO: Byte = 0x01
    const val TYPE_AUDIO: Byte = 0x02
    const val TYPE_META: Byte = 0x03

    fun encode(type: Byte, payload: ByteArray): ByteArray {
        val out = ByteArray(1 + payload.size)
        out[0] = type
        payload.copyInto(out, destinationOffset = 1)
        return out
    }

    fun typeOf(frame: ByteArray): Byte? = frame.firstOrNull()

    fun payloadOf(frame: ByteArray): ByteArray =
        if (frame.size <= 1) ByteArray(0) else frame.copyOfRange(1, frame.size)
}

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

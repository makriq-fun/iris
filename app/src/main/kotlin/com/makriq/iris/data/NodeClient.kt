package com.makriq.iris.data

import com.makriq.iris.protocol.net.NodeTls
import com.makriq.iris.protocol.node.NodeCameraDto
import com.makriq.iris.protocol.node.NodeConnectionUri
import com.makriq.iris.protocol.node.NodeEventDto
import com.makriq.iris.protocol.node.NodeInfoResponse
import com.makriq.iris.protocol.node.NodeLiveFrame
import com.makriq.iris.protocol.node.NodePtzRequest
import com.makriq.iris.protocol.node.NodeRecordingDto
import com.makriq.iris.protocol.rps.PtzDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.io.OutputStream
import java.net.URLEncoder
import java.time.LocalDate

class NodeHttpException(val statusCode: Int, message: String) : IOException(message)

/**
 * HTTP + WebSocket client for talking to a self-hosted Iris Node server.
 *
 * Uses [NodeTls] so both standard CA HTTPS (domain) and SPKI-pinned self-signed TLS
 * (bare VPS IP) work transparently for REST, WebSocket live streams, ExoPlayer MP4 playback,
 * and Coil event/preview images.
 */
class NodeClient(
    val connection: NodeConnectionUri,
    val http: OkHttpClient = NodeTls.clientBuilder(
        tlsPin = connection.tlsPin,
        bearerToken = connection.token,
    ).build(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val baseUrl = NodeConnectionUri.normalizeBaseUrl(connection.baseUrl)

    suspend fun fetchInfo(): NodeInfoResponse = withContext(Dispatchers.IO) {
        val text = getText("/api/v1/info")
        json.decodeFromString(NodeInfoResponse.serializer(), text)
    }

    suspend fun fetchCameras(): List<NodeCameraDto> = withContext(Dispatchers.IO) {
        val text = getText("/api/v1/cameras")
        json.decodeFromString(ListSerializer(NodeCameraDto.serializer()), text)
    }

    suspend fun fetchRecordings(serial: String, day: LocalDate): List<NodeRecordingDto> =
        withContext(Dispatchers.IO) {
            val encodedSerial = encode(serial)
            val text = getText("/api/v1/cameras/$encodedSerial/recordings?date=$day")
            json.decodeFromString(ListSerializer(NodeRecordingDto.serializer()), text)
        }

    suspend fun fetchEvents(serial: String, limit: Int = 80): List<NodeEventDto> =
        withContext(Dispatchers.IO) {
            val encodedSerial = encode(serial)
            val text = getText("/api/v1/events?serial=$encodedSerial&limit=$limit")
            json.decodeFromString(ListSerializer(NodeEventDto.serializer()), text)
        }

    suspend fun sendPtz(
        serial: String,
        direction: PtzDirection,
        step: Int,
        start: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        val body = json.encodeToString(
            NodePtzRequest.serializer(),
            NodePtzRequest(direction = direction.name, step = step, start = start),
        ).toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url("$baseUrl/api/v1/cameras/${encode(serial)}/ptz")
            .post(body)
            .build()
        runCatching {
            http.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun downloadPreviewBytes(serial: String): ByteArray? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl/api/v1/cameras/${encode(serial)}/preview")
            .get()
            .build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.bytes()?.takeIf { it.isNotEmpty() } else null
            }
        }.getOrNull()
    }

    suspend fun downloadRecordingToStream(recordingId: String, output: OutputStream): Boolean =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/recordings/${encode(recordingId)}?download=1")
                .get()
                .build()
            runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val body = resp.body ?: return@use false
                    body.byteStream().use { input ->
                        input.copyTo(output, bufferSize = 32 * 1024)
                    }
                    true
                }
            }.getOrDefault(false)
        }

    fun recordingUrl(recordingId: String): String =
        "$baseUrl/api/v1/recordings/${encode(recordingId)}"

    fun eventImageUrl(imagePath: String): String {
        if (imagePath.isBlank()) return ""
        if (imagePath.startsWith("http://") || imagePath.startsWith("https://")) return imagePath
        val clean = if (imagePath.startsWith("/")) imagePath else "/$imagePath"
        return "$baseUrl$clean"
    }

    fun openLiveWebSocket(
        serial: String,
        onVideoUnit: (ByteArray) -> Unit,
        onAudioFrame: (ByteArray) -> Unit,
        onFirstFrame: () -> Unit,
        onFailure: (Throwable?) -> Unit,
    ): WebSocket {
        val wsUrl = NodeConnectionUri.toWebSocketUrl(
            baseUrl = baseUrl,
            pathAndQuery = "/api/v1/cameras/${encode(serial)}/live",
        )
        val req = Request.Builder().url(wsUrl).build()
        var firstSeen = false
        return http.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val raw = bytes.toByteArray()
                    val type = NodeLiveFrame.typeOf(raw) ?: return
                    val payload = NodeLiveFrame.payloadOf(raw)
                    when (type) {
                        NodeLiveFrame.TYPE_VIDEO -> {
                            if (payload.isNotEmpty()) {
                                if (!firstSeen) {
                                    firstSeen = true
                                    onFirstFrame()
                                }
                                onVideoUnit(payload)
                            }
                        }

                        NodeLiveFrame.TYPE_AUDIO -> {
                            if (payload.isNotEmpty()) onAudioFrame(payload)
                        }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onFailure(null)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val err = if (response != null && response.code == 401) {
                        NodeHttpException(401, "unauthorized")
                    } else {
                        t
                    }
                    onFailure(err)
                }
            },
        )
    }

    private fun getText(path: String): String {
        val req = Request.Builder()
            .url("$baseUrl$path")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw NodeHttpException(resp.code, "HTTP ${resp.code}: $body")
            }
            return body
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}

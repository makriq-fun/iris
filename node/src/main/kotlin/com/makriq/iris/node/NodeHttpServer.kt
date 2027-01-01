package com.makriq.iris.node

import com.makriq.iris.protocol.node.NodeErrorResponse
import com.makriq.iris.protocol.node.NodeEventDto
import com.makriq.iris.protocol.node.NodeInfoResponse
import com.makriq.iris.protocol.node.NodeLiveCommand
import com.makriq.iris.protocol.node.NodePinRequest
import com.makriq.iris.protocol.node.NodePinResponse
import com.makriq.iris.protocol.node.NodePtzRequest
import com.makriq.iris.protocol.node.NodeRecordingDayDto
import com.makriq.iris.protocol.node.NodeRecordingDto
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.StreamQuality
import io.ktor.http.ContentDisposition
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.seconds

const val IRIS_NODE_VERSION = "1.5.0"

fun buildIrisNodeServer(
    config: NodeConfig,
    db: NodeDatabase,
    hub: CameraHub,
    tlsMaterial: TlsMaterial?,
    startedAtMs: Long = System.currentTimeMillis(),
): EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration> {
    val env = applicationEnvironment {
        log = LoggerFactory.getLogger("IrisNode")
    }
    return embeddedServer(
        factory = Netty,
        environment = env,
        configure = {
            if (tlsMaterial != null) {
                sslConnector(
                    keyStore = tlsMaterial.keyStore,
                    keyAlias = tlsMaterial.keyAlias,
                    keyStorePassword = { tlsMaterial.password.toCharArray() },
                    privateKeyPassword = { tlsMaterial.password.toCharArray() },
                ) {
                    host = config.listenHost
                    port = config.listenPort
                }
            } else {
                connector {
                    host = config.listenHost
                    port = config.listenPort
                }
            }
        },
        module = {
            configureIrisNodeModule(
                config = config,
                db = db,
                hub = hub,
                startedAtMs = startedAtMs,
            )
        },
    )
}

fun Application.configureIrisNodeModule(
    config: NodeConfig,
    db: NodeDatabase,
    hub: CameraHub,
    startedAtMs: Long = System.currentTimeMillis(),
) {
    val dataDir = File(config.storage.dir)
    val serverZone = config.resolvedZoneId()
    val apiJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    install(ContentNegotiation) {
        json(apiJson)
    }
    install(PartialContent)
    install(WebSockets) {
        pingPeriod = 20.seconds
        timeout = 30.seconds
        maxFrameSize = 8L * 1024 * 1024
        masking = false
    }

    suspend fun ApplicationCall.requireAuth(): TokenRecord? {
        val header = request.headers[HttpHeaders.Authorization]
        val raw = when {
            header != null && header.startsWith("Bearer ", ignoreCase = true) ->
                header.substring(7).trim()
            else -> request.queryParameters["token"]?.trim().orEmpty()
        }
        val record = db.verifyToken(raw)
        if (record == null) {
            respond(HttpStatusCode.Unauthorized, NodeErrorResponse("unauthorized"))
            return null
        }
        return record
    }

    routing {
        get("/health") {
            call.respond(mapOf("status" to "ok", "version" to IRIS_NODE_VERSION))
        }

        get("/api/v1/info") {
            val token = call.requireAuth() ?: return@get
            val stats = db.storageStats()
            val freeBytes = runCatching { dataDir.usableSpace }.getOrDefault(0L)
            call.respond(
                NodeInfoResponse(
                    version = IRIS_NODE_VERSION,
                    tokenName = token.name,
                    uptimeSeconds = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L),
                    storageUsedBytes = stats.totalRecordingBytes,
                    storageLimitBytes = config.storage.maxBytes,
                    storageFreeBytes = freeBytes,
                    recordingCount = stats.recordingCount,
                    cameraCount = hub.cameraCount(),
                    pinnedRecordingCount = stats.pinnedRecordingCount,
                    timezone = serverZone.id,
                ),
            )
        }

        get("/api/v1/cameras") {
            call.requireAuth() ?: return@get
            call.respond(hub.listCameras())
        }

        get("/api/v1/cameras/{serial}/preview") {
            call.requireAuth() ?: return@get
            val serial = call.parameters["serial"].orEmpty()
            val file = hub.previewFile(serial)
            if (file == null || !file.exists()) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("preview_not_available"))
                return@get
            }
            call.respondFile(file)
        }

        post("/api/v1/cameras/{serial}/ptz") {
            call.requireAuth() ?: return@post
            val serial = call.parameters["serial"].orEmpty()
            val body = runCatching { call.receive<NodePtzRequest>() }.getOrNull()
            if (body == null) {
                call.respond(HttpStatusCode.BadRequest, NodeErrorResponse("invalid_body"))
                return@post
            }
            val dir = runCatching { PtzDirection.valueOf(body.direction.uppercase()) }.getOrNull()
            if (dir == null) {
                call.respond(HttpStatusCode.BadRequest, NodeErrorResponse("invalid_direction"))
                return@post
            }
            val ok = hub.sendPtz(serial, dir, body.step.coerceIn(1, 8), body.start)
            if (!ok) {
                call.respond(HttpStatusCode.Conflict, NodeErrorResponse("camera_not_connected"))
                return@post
            }
            call.respond(HttpStatusCode.OK, mapOf("ok" to true))
        }

        get("/api/v1/cameras/{serial}/recordings") {
            call.requireAuth() ?: return@get
            val serial = call.parameters["serial"].orEmpty()
            val pinnedOnly = call.request.queryParameters["pinnedOnly"] == "1" ||
                call.request.queryParameters["pinnedOnly"].equals("true", ignoreCase = true)
            val fromParam = call.request.queryParameters["fromEpochMs"]?.toLongOrNull()
            val toParam = call.request.queryParameters["toEpochMs"]?.toLongOrNull()

            val (fromMs, toMs) = if (fromParam != null && toParam != null) {
                fromParam to toParam
            } else {
                val dateStr = call.request.queryParameters["date"]
                val day = runCatching {
                    if (dateStr.isNullOrBlank()) LocalDate.now(serverZone) else LocalDate.parse(dateStr)
                }.getOrElse {
                    call.respond(HttpStatusCode.BadRequest, NodeErrorResponse("invalid_date"))
                    return@get
                }
                val start = day.atStartOfDay(serverZone).toInstant().toEpochMilli()
                val end = day.plusDays(1).atStartOfDay(serverZone).toInstant().toEpochMilli() - 1L
                start to end
            }

            val rows = db.listRecordingsInRange(serial, fromMs, toMs, pinnedOnly = pinnedOnly)
            call.respond(
                rows.map { row ->
                    NodeRecordingDto(
                        id = row.id,
                        serial = row.serial,
                        startTime = row.startTime,
                        endTime = row.endTime,
                        durationSeconds = row.durationSeconds,
                        sizeBytes = row.sizeBytes,
                        triggerKind = row.triggerKind,
                        source = row.source,
                        fileName = File(row.filePath).name,
                        startEpochMs = row.startEpochMs,
                        pinned = row.pinned,
                    )
                },
            )
        }

        get("/api/v1/cameras/{serial}/recordings/days") {
            call.requireAuth() ?: return@get
            val serial = call.parameters["serial"].orEmpty()
            val tzOffsetMin = call.request.queryParameters["tzOffsetMinutes"]?.toIntOrNull()
            val targetZone = if (tzOffsetMin != null) {
                ZoneOffset.ofTotalSeconds((tzOffsetMin.coerceIn(-14 * 60, 14 * 60)) * 60)
            } else {
                serverZone
            }
            val timestamps = db.listRecordingTimestamps(serial)
            val grouped = LinkedHashMap<LocalDate, Pair<Int, Int>>()
            for ((epochMs, pinned) in timestamps) {
                val day = Instant.ofEpochMilli(epochMs).atZone(targetZone).toLocalDate()
                val prev = grouped[day] ?: (0 to 0)
                grouped[day] = (prev.first + 1) to (prev.second + if (pinned) 1 else 0)
            }
            call.respond(
                grouped.entries.map { (day, counts) ->
                    NodeRecordingDayDto(
                        date = day.toString(),
                        count = counts.first,
                        pinnedCount = counts.second,
                    )
                },
            )
        }

        post("/api/v1/recordings/{id}/pin") {
            call.requireAuth() ?: return@post
            val id = call.parameters["id"].orEmpty()
            val body = runCatching { call.receive<NodePinRequest>() }.getOrNull()
            if (body == null) {
                call.respond(HttpStatusCode.BadRequest, NodeErrorResponse("invalid_body"))
                return@post
            }
            if (!db.setRecordingPinned(id, body.pinned)) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("recording_not_found"))
                return@post
            }
            call.respond(NodePinResponse(id = id, pinned = body.pinned))
        }

        get("/api/v1/recordings/{id}") {
            call.requireAuth() ?: return@get
            val id = call.parameters["id"].orEmpty()
            val row = db.getRecording(id)
            if (row == null) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("recording_not_found"))
                return@get
            }
            val file = File(dataDir, row.filePath)
            if (!file.exists() || !file.isFile) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("file_missing"))
                return@get
            }
            if (call.request.queryParameters["download"] == "1") {
                call.response.header(
                    HttpHeaders.ContentDisposition,
                    ContentDisposition.Attachment.withParameter(
                        ContentDisposition.Parameters.FileName,
                        file.name,
                    ).toString(),
                )
            }
            call.respondFile(file)
        }

        get("/api/v1/events") {
            call.requireAuth() ?: return@get
            val serial = call.request.queryParameters["serial"].orEmpty()
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 80
            if (serial.isBlank()) {
                call.respond(HttpStatusCode.BadRequest, NodeErrorResponse("missing_serial"))
                return@get
            }
            val rows = db.listEvents(serial, limit)
            call.respond(rows.map { hub.toEventDto(it) })
        }

        get("/api/v1/events/recent") {
            call.requireAuth() ?: return@get
            val since = call.request.queryParameters["sinceEpochMs"]?.toLongOrNull() ?: 0L
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
            val rows = db.listEventsSince(since, limit)
            call.respond(rows.map { hub.toEventDto(it) })
        }

        webSocket("/api/v1/events/stream") {
            val header = call.request.headers[HttpHeaders.Authorization]
            val raw = when {
                header != null && header.startsWith("Bearer ", ignoreCase = true) ->
                    header.substring(7).trim()
                else -> call.request.queryParameters["token"]?.trim().orEmpty()
            }
            val token = db.verifyToken(raw)
            if (token == null) {
                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "unauthorized"))
                return@webSocket
            }

            val revokeWatch = launch(Dispatchers.IO) {
                while (isActive) {
                    delay(5_000L)
                    if (!db.isTokenNameActive(token.name)) {
                        runCatching { close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "revoked")) }
                        break
                    }
                }
            }
            val sender = launch(Dispatchers.IO) {
                try {
                    hub.eventStream.collect { dto ->
                        send(Frame.Text(apiJson.encodeToString(NodeEventDto.serializer(), dto)))
                    }
                } catch (_: Throwable) {
                    // Client disconnected
                }
            }
            try {
                for (frame in incoming) {
                    if (frame is Frame.Close) break
                }
            } finally {
                revokeWatch.cancel()
                sender.cancel()
            }
        }

        get("/api/v1/events/{id}/image") {
            call.requireAuth() ?: return@get
            val id = call.parameters["id"].orEmpty()
            val row = db.getEvent(id)
            if (row == null || row.imagePath.isBlank()) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("image_not_found"))
                return@get
            }
            val file = File(dataDir, row.imagePath)
            if (!file.exists()) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("image_missing"))
                return@get
            }
            call.response.header(HttpHeaders.CacheControl, "private, max-age=86400")
            call.respondFile(file)
        }

        get("/api/v1/cameras/{serial}/detections") {
            call.requireAuth() ?: return@get
            val serial = call.parameters["serial"].orEmpty()
            if (serial.isBlank()) {
                call.respond(HttpStatusCode.BadRequest, NodeErrorResponse("missing_serial"))
                return@get
            }
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 80
            val rows = db.listLocalDetections(serial, limit)
            call.respond(rows.map { hub.toDetectionDto(it) })
        }

        get("/api/v1/cameras/{serial}/detection/stats") {
            call.requireAuth() ?: return@get
            val serial = call.parameters["serial"].orEmpty()
            if (serial.isBlank()) {
                call.respond(HttpStatusCode.BadRequest, NodeErrorResponse("missing_serial"))
                return@get
            }
            val stats = hub.detectionStats(serial)
            if (stats == null) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("camera_not_found"))
                return@get
            }
            call.respond(stats)
        }

        get("/api/v1/detections/{id}/image") {
            call.requireAuth() ?: return@get
            val id = call.parameters["id"].orEmpty()
            val row = db.getLocalDetection(id)
            if (row == null || row.imagePath.isBlank()) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("image_not_found"))
                return@get
            }
            val file = File(dataDir, row.imagePath)
            if (!file.exists()) {
                call.respond(HttpStatusCode.NotFound, NodeErrorResponse("image_missing"))
                return@get
            }
            call.response.header(HttpHeaders.CacheControl, "private, max-age=86400")
            call.respondFile(file)
        }

        webSocket("/api/v1/cameras/{serial}/live") {
            val header = call.request.headers[HttpHeaders.Authorization]
            val raw = when {
                header != null && header.startsWith("Bearer ", ignoreCase = true) ->
                    header.substring(7).trim()
                else -> call.request.queryParameters["token"]?.trim().orEmpty()
            }
            val token = db.verifyToken(raw)
            if (token == null) {
                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "unauthorized"))
                return@webSocket
            }
            val serial = call.parameters["serial"].orEmpty()
            val worker = hub.worker(serial)
            if (worker == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "camera_not_found"))
                return@webSocket
            }

            val requestedQuality = call.request.queryParameters["quality"]?.let { q ->
                when {
                    q.equals("HD", ignoreCase = true) -> StreamQuality.HD
                    q.equals("SD", ignoreCase = true) -> StreamQuality.SD
                    else -> null
                }
            }

            val subscriber = worker.subscribeLive(token.name, requestedQuality = requestedQuality)
            // Periodically verify the token has not been revoked while streaming.
            val revokeWatch = launch(Dispatchers.IO) {
                while (isActive) {
                    delay(5_000L)
                    if (!db.isTokenNameActive(token.name)) {
                        worker.disconnectTokenSubscribers(token.name)
                        break
                    }
                }
            }
            val sender = launch(Dispatchers.IO) {
                try {
                    for (packet in subscriber.frames) {
                        send(Frame.Binary(fin = true, data = packet))
                    }
                } catch (_: Throwable) {
                    // Client disconnected
                } finally {
                    runCatching { close(CloseReason(CloseReason.Codes.NORMAL, "closed")) }
                }
            }
            try {
                for (frame in incoming) {
                    when (frame) {
                        is Frame.Close -> break
                        is Frame.Text -> {
                            val cmd = runCatching {
                                apiJson.decodeFromString(NodeLiveCommand.serializer(), frame.readText())
                            }.getOrNull()
                            val nextQ = when {
                                cmd?.quality.equals("HD", ignoreCase = true) -> StreamQuality.HD
                                cmd?.quality.equals("SD", ignoreCase = true) -> StreamQuality.SD
                                else -> null
                            }
                            if (nextQ != null) {
                                worker.updateSubscriberQuality(subscriber, nextQ)
                            }
                        }
                        else -> Unit
                    }
                }
            } finally {
                revokeWatch.cancel()
                worker.unsubscribeLive(subscriber)
                sender.cancel()
            }
        }
    }
}

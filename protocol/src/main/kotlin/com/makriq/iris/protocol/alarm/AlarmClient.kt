package com.makriq.iris.protocol.alarm

import com.makriq.iris.protocol.IrisJson
import com.makriq.iris.protocol.IrisProtocolException
import com.makriq.iris.protocol.net.IrisTls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

enum class EventKind {
    HUMAN,
    MOTION,
    VEHICLE,
    DOORBELL,
    PET,
    LINE_CROSS,
    AREA_INTRUSION,
    FACE,
    OTHER,
}

data class AlarmEvent(
    val id: String,
    val timeText: String,
    val time: LocalDateTime?,
    val kind: EventKind,
    val rawEvent: String,
    val channel: Int,
    val imageUrl: String,
    val deviceUt: Long,
    val deviceTz: String,
    val serial: String = "",
    val epochMs: Long = 0L,
    val recordingId: String? = null,
    val recordingOffsetSeconds: Int = 0,
) {
    /** Stable cache key without expiring pre-signed query tokens. */
    val stableImageKey: String get() = imageUrl.substringBefore('?')
}

class AlarmClient(
    private val http: OkHttpClient = defaultHttpClient(),
    private val hosts: List<String> = DEFAULT_HOSTS,
) {
    suspend fun query(
        serial: String,
        pmsCode: String,
        ownerId: String,
        from: LocalDateTime,
        to: LocalDateTime,
        page: Int = 1,
        pageSize: Int = 50,
        timeoutSeconds: Long = 15,
    ): List<AlarmEvent> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("msg", "alarm_query")
            put("pgnum", page)
            put("pgsize", pageSize)
            put("sn", serial)
            put("auth", pmsCode)
            put("am", "1")
            put("st", TIME_FORMAT.format(from))
            put("et", TIME_FORMAT.format(to))
            put("ch", 0)
            put("fttp", "or")
            put("labelfttp", "or")
            put("labeldet", true)
            if (ownerId.isNotBlank()) put("muserid", ownerId)
        }.toString()

        val client = http.newBuilder()
            .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .build()

        val failures = mutableListOf<String>()
        for (host in hosts) {
            val request = Request.Builder()
                .url("https://$host:6502/v2")
                .header("User-Agent", USER_AGENT)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            val text = runCatching {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) response.body?.string().orEmpty() else "http_${response.code}"
                }
            }.getOrElse { error ->
                failures += "$host:${error.javaClass.simpleName}"
                continue
            }
            val parsed = parse(text)
            if (parsed == null) {
                failures += "$host:rejected"
                continue
            }
            return@withContext parsed
        }
        throw IrisProtocolException(IrisProtocolException.Stage.ALARM, failures.joinToString("|"))
    }

    private fun parse(text: String): List<AlarmEvent>? {
        val root = runCatching { IrisJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val code = root["code"]?.jsonPrimitive?.content ?: return null
        if (code != "200" && code != "2000") return null
        val list = root["msglist"]?.jsonArray ?: return emptyList()
        return list.mapNotNull { element ->
            runCatching { element.jsonObject }.getOrNull()?.toEvent()
        }
    }

    private fun JsonObject.toEvent(): AlarmEvent {
        val event = str("event")
        val timeText = str("tm").ifBlank { str("time") }
        val picture = runCatching { this["picinfo"]!!.jsonObject.str("url") }.getOrDefault("")
        val parsedTime = runCatching { LocalDateTime.parse(timeText, TIME_FORMAT) }.getOrNull()
        val id = str("id").ifBlank { "$timeText-$event-${picture.hashCode()}" }
        return AlarmEvent(
            id = id,
            timeText = timeText,
            time = parsedTime,
            kind = classify(event),
            rawEvent = event,
            channel = str("ch").toIntOrNull() ?: 0,
            imageUrl = picture,
            deviceUt = str("devut").toLongOrNull() ?: 0L,
            deviceTz = str("devtz"),
        )
    }

    companion object {
        val DEFAULT_HOSTS = listOf(
            "45.255.134.177",
            "access-pms.secu100.net",
            "165.154.179.103",
        )
        const val USER_AGENT = "null-null-funsdk-v1.6.4f-Android"
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        fun classify(rawEvent: String): EventKind {
            val value = rawEvent.lowercase()
            return when {
                "human" in value || "person" in value -> EventKind.HUMAN
                "face" in value -> EventKind.FACE
                "doorbell" in value || "ring" in value || "visitor" in value -> EventKind.DOORBELL
                "car" in value || "vehicle" in value -> EventKind.VEHICLE
                "pet" in value || "animal" in value || "dog" in value || "cat" in value -> EventKind.PET
                "crossline" in value || "line" in value || "tripwire" in value -> EventKind.LINE_CROSS
                "area" in value || "intrusion" in value || "region" in value -> EventKind.AREA_INTRUSION
                "motion" in value || "move" in value || "md" in value -> EventKind.MOTION
                else -> EventKind.OTHER
            }
        }

        fun defaultHttpClient(): OkHttpClient = IrisTls.clientBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

private fun JsonObject.str(key: String): String =
    runCatching { this[key]!!.jsonPrimitive.content }.getOrDefault("")

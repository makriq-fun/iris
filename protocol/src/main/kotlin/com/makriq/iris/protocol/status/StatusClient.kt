package com.makriq.iris.protocol.status

import com.makriq.iris.protocol.IrisJson
import com.makriq.iris.protocol.IrisProtocolException
import com.makriq.iris.protocol.net.IrisTls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class DeviceStatus(
    val serverIp: String,
    val serverPort: String,
    val status: String,
    val messageType: String,
) {
    val isOnline: Boolean
        get() = status.equals("Online", ignoreCase = true) ||
            status.equals("1", ignoreCase = true)

    val hasRoute: Boolean
        get() = serverIp.isNotBlank() && serverPort.isNotBlank() && serverPort != "0"
}

/**
 * 6510 status lookup with mandatory `MULTIQUERY` fallback whenever `LOCALQUERY`
 * returns a stale cached `Offline` result.
 */
class StatusClient(
    private val base: String = "https://pub-status.secu100.net:7605/",
    private val http: OkHttpClient = defaultHttpClient(),
    private val retryDelayMillis: Long = 450,
) {
    suspend fun status(serial: String, authCode: String): DeviceStatus = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        val first = query(serial, authCode, "MSG_STATUS_LOCALQUERY_REQ", errors)
        if (first != null && first.isOnline && first.hasRoute) return@withContext first

        if (retryDelayMillis > 0) delay(retryDelayMillis)
        val second = query(serial, authCode, "MSG_STATUS_MULTIQUERY_REQ", errors)
        when {
            second != null && second.hasRoute && second.isOnline -> second
            first != null && first.hasRoute -> first
            second != null && second.hasRoute -> second
            first != null || second != null -> throw IrisProtocolException(
                IrisProtocolException.Stage.STATUS,
                "device_offline:" + listOfNotNull(first, second).joinToString("|") {
                    "${it.status}/${it.serverIp}:${it.serverPort}"
                },
            )
            else -> throw IrisProtocolException(
                IrisProtocolException.Stage.STATUS,
                "status_unreachable:" + errors.joinToString("|"),
            )
        }
    }

    /** Non-throwing probe for UI status badges (online/offline/unknown). */
    suspend fun probeOnline(serial: String, authCode: String): Boolean? = runCatching {
        val result = status(serial, authCode)
        result.isOnline && result.hasRoute
    }.recoverCatching { err ->
        if (err is IrisProtocolException && err.reason.startsWith("device_offline")) {
            false
        } else {
            null
        }
    }.getOrNull()

    private fun query(
        serial: String,
        authCode: String,
        messageType: String,
        errors: MutableList<String>,
    ): DeviceStatus? {
        val payload = buildJsonObject {
            put(
                "StatusProtocol",
                buildJsonObject {
                    put(
                        "Header",
                        buildJsonObject {
                            put("Version", "1.0")
                            put("CSeq", "1")
                            put("MessageType", messageType)
                        },
                    )
                    put(
                        "Body",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("SerialNumber", serial)
                                    put("AuthCode", authCode)
                                },
                            )
                        },
                    )
                },
            )
        }.toString()

        val request = Request.Builder()
            .url(base)
            .header("Accept", "*/*")
            .header("User-Agent", "null-null-funsdk-v1.6.4b-Android")
            .header("Content-Type", "text/html")
            .post(payload.toRequestBody("text/html".toMediaType()))
            .build()

        val text = runCatching {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    errors += "http_${response.code}"
                    return null
                }
                response.body?.string().orEmpty()
            }
        }.getOrElse {
            errors += "${it.javaClass.simpleName}:${it.message}"
            return null
        }
        if (text.isBlank()) {
            errors += "empty"
            return null
        }
        val json = runCatching { IrisJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val proto = json["StatusProtocol"]?.jsonObject ?: return null
        val header = proto["Header"]?.jsonObject
        val body = proto["Body"]?.jsonArray ?: return null
        val entry = body.firstOrNull()?.jsonObject ?: return null
        val ip = entry.str("ServerIP")
        val port = entry.str("ServerPort")
        val status = entry.str("Status").ifBlank { entry.str("DevStatus") }
        return DeviceStatus(
            serverIp = ip,
            serverPort = port,
            status = status,
            messageType = header?.get("MessageType")?.jsonPrimitive?.content.orEmpty(),
        )
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = IrisTls.clientBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }
}

internal fun JsonObject.str(key: String): String {
    val value = this[key] ?: return ""
    return when (value) {
        is JsonPrimitive -> value.content
        else -> value.toString()
    }
}

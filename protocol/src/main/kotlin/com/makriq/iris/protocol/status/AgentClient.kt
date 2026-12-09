package com.makriq.iris.protocol.status

import com.makriq.iris.protocol.IrisJson
import com.makriq.iris.protocol.IrisProtocolException
import com.makriq.iris.protocol.net.MinimalHttp
import com.makriq.iris.protocol.rps.RelayEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class AgentClient(
    private val maxAttempts: Int = 3,
) {
    companion object {
        const val SERVICE_CONTROL = "RpsCmd"
        const val STEP_CONTROL = "0"
        const val SERVICE_MEDIA = "RpsAV"
        const val STEP_MEDIA = "8"
    }

    suspend fun selectRelay(
        status: DeviceStatus,
        serial: String,
        authCode: String,
        clientToken: String,
        sessionToken: String,
        serviceType: String = SERVICE_CONTROL,
        step: String = STEP_CONTROL,
    ): RelayEndpoint = withContext(Dispatchers.IO) {
        var lastReason = "no_route"
        repeat(maxAttempts) { attempt ->
            val result = runCatching {
                query(status, serial, authCode, clientToken, sessionToken, serviceType, step)
            }
            result.getOrNull()?.let { return@withContext it }
            lastReason = result.exceptionOrNull()?.message ?: "relay_error"
            if (attempt < maxAttempts - 1) delay(400L + attempt * 600L)
        }
        throw IrisProtocolException(IrisProtocolException.Stage.RELAY, lastReason)
    }

    private fun query(
        status: DeviceStatus,
        serial: String,
        authCode: String,
        clientToken: String,
        sessionToken: String,
        serviceType: String,
        step: String,
    ): RelayEndpoint {
        val payload = buildJsonObject {
            put(
                "AgentProtocol",
                buildJsonObject {
                    put(
                        "Body",
                        buildJsonObject {
                            put("Authcode", authCode)
                            put("ClientToken", clientToken)
                            put("DestPort", "34567")
                            put("Encrypt", "1")
                            put("SerialNumber", serial)
                            put("ServiceType", serviceType)
                            put("SessionId", sessionToken)
                            put("Step", step)
                        },
                    )
                    put(
                        "Header",
                        buildJsonObject {
                            put("Version", "1.0")
                            put("MessageType", "MSG_CLI_NEED_CON_REQ")
                        },
                    )
                },
            )
        }.toString()

        val url = "https://${status.serverIp}:${status.serverPort}/"
        val response = try {
            MinimalHttp.post(url, payload, timeoutMs = 10_000, relaxedTls = true)
        } catch (error: Exception) {
            val plain = "http://${status.serverIp}:${status.serverPort}/"
            runCatching { MinimalHttp.post(plain, payload, timeoutMs = 10_000) }
                .getOrElse { throw error }
        }
        if (response.isBlank()) throw IllegalStateException("empty_relay_response")
        val body = runCatching {
            IrisJson.parseToJsonElement(response).jsonObject["AgentProtocol"]!!.jsonObject
        }.getOrNull() ?: throw IllegalStateException("relay_response_not_json")
        val header = runCatching { body["Header"]!!.jsonObject }.getOrNull()
        val errorNum = header?.get("ErrorNum")?.jsonPrimitive?.content?.toIntOrNull() ?: 200
        if (errorNum != 200 && errorNum != 0) {
            throw IllegalStateException("relay_error_num:$errorNum")
        }
        val inner = runCatching { body["Body"]!!.jsonObject }.getOrNull()
            ?: throw IllegalStateException("relay_response_without_body")
        val host = inner.str("AgentServerIp").ifBlank { inner.str("AgentServerDNS") }
        val port = inner.str("AgentServerPort").toIntOrNull() ?: 0
        if (host.isBlank() || port <= 0) throw IllegalStateException("relay_address_missing")
        return RelayEndpoint(
            host = host,
            port = port,
            randomStr = inner.str("RandomStr"),
        )
    }
}

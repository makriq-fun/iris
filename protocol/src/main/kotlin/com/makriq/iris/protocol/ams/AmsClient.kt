package com.makriq.iris.protocol.ams

import com.makriq.iris.protocol.IrisJson
import com.makriq.iris.protocol.IrisProtocolException
import com.makriq.iris.protocol.crypto.AmsCrypto
import com.makriq.iris.protocol.crypto.AmsSignature
import com.makriq.iris.protocol.crypto.MillisStamp
import com.makriq.iris.protocol.net.IrisTls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

interface AmsApi {
    suspend fun login(
        account: String,
        password: String,
        isoCode: String,
        regions: List<Region> = AmsRegions.all,
    ): LoginOutcome

    suspend fun devices(session: AccountSession): List<CameraDevice>
}

class AmsClient(
    private val identity: AmsIdentity = AmsIdentity(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val http: OkHttpClient = defaultHttpClient(),
) : AmsApi {
    private val stamp = MillisStamp(clock)

    override suspend fun login(
        account: String,
        password: String,
        isoCode: String,
        regions: List<Region>,
    ): LoginOutcome = withContext(Dispatchers.IO) {
        val trimmedAccount = account.trim()
        if (trimmedAccount.isEmpty() || password.isEmpty()) {
            return@withContext LoginOutcome.Failed("account_empty")
        }

        val attempts = mutableListOf<Pair<String, String>>()
        var anyTransportError: Throwable? = null

        for (region in regions) {
            val effectiveIso = isoCode.ifBlank { region.defaultIso }
            val form = buildList {
                add("account" to trimmedAccount)
                add("pass" to password)
                add("isoCode" to effectiveIso)
            }.joinToString("&") { (key, value) ->
                "$key=" + URLEncoder.encode(value, "UTF-8")
            }

            val envelope = when (val call = call(region.base, "loginExist", params = form)) {
                is CallResult.Ok -> call.envelope
                is CallResult.Failed -> {
                    if (call.cause != null) anyTransportError = call.cause
                    attempts += region.base to call.reason
                    continue
                }
            }
            when (val code = envelope.code) {
                "2000", "200" -> {
                    val data = envelope.data
                    val token = data.scalar("accessToken")
                    if (token.isEmpty()) return@withContext LoginOutcome.Failed("login_without_token")
                    val claims = JwtClaims.parse(token)
                    return@withContext LoginOutcome.Success(
                        AccountSession(
                            base = region.base,
                            regionId = resolveRegionId(region.base, claims.isoCode),
                            accessToken = token,
                            refreshToken = data.scalar("refreshToken"),
                            expiresAtEpochSeconds = claims.expiresAt,
                        ),
                    )
                }

                "4025" -> {
                    attempts += region.base to code
                    continue
                }

                "4000", "4001", "4026", "4027" -> {
                    return@withContext LoginOutcome.Rejected(code, envelope.message)
                }

                else -> {
                    attempts += region.base to code
                    continue
                }
            }
        }

        if (attempts.all { it.second.startsWith("transport:") } && anyTransportError != null) {
            LoginOutcome.Failed("transport", anyTransportError)
        } else {
            LoginOutcome.UnknownAccount(attempts)
        }
    }

    override suspend fun devices(session: AccountSession): List<CameraDevice> =
        withContext(Dispatchers.IO) {
            val envelope = when (val call = call(session.base, "msdlistCode", token = session.accessToken)) {
                is CallResult.Ok -> call.envelope
                is CallResult.Failed -> throw IrisProtocolException(
                    IrisProtocolException.Stage.DEVICE_LIST,
                    call.reason,
                    call.cause,
                )
            }
            if (envelope.code !in setOf("2000", "200")) {
                throw IrisProtocolException(
                    IrisProtocolException.Stage.DEVICE_LIST,
                    "code=${envelope.code} ${envelope.message}".trim(),
                )
            }
            buildList {
                envelope.data.rows("mine").forEach { add(it.toDevice(shared = false)) }
                envelope.data.rows("share").forEach { add(it.toDevice(shared = true)) }
            }.filter { it.serial.isNotBlank() }
        }

    private fun JsonObject.rows(key: String): List<JsonObject> =
        runCatching { this[key]!!.jsonArray.mapNotNull { it as? JsonObject } }
            .getOrDefault(emptyList())

    private fun JsonObject.toDevice(shared: Boolean): CameraDevice {
        val codes = buildMap {
            ServiceCode.entries.forEach { service ->
                scalar(service.key).takeIf { it.isNotBlank() }?.let { put(service.key, it) }
            }
        }
        val displayName = scalar("nickname").ifBlank { scalar("name") }.ifBlank { "Камера" }
        val token = runCatching {
            val nested = this["deviceToken"]!!.jsonObject
            nested.scalar("AdminToken").ifBlank { nested.scalar("adminToken") }
        }.getOrDefault("")
        return CameraDevice(
            serial = scalar("uuid").ifBlank { scalar("sn") }.trim(),
            name = displayName,
            shared = shared,
            adminToken = token,
            serviceCodes = codes,
            ownerId = scalar("deviceOwnerId").ifBlank { scalar("muserid") },
            permissions = scalar("permissions").ifBlank { scalar("powers") },
            rawName = scalar("name"),
        )
    }

    private sealed interface CallResult {
        data class Ok(val envelope: Envelope) : CallResult
        data class Failed(val reason: String, val cause: Throwable? = null) : CallResult
    }

    private class Envelope(val code: String, val message: String, val data: JsonObject)

    private fun call(
        base: String,
        endpoint: String,
        token: String = "",
        params: String? = null,
    ): CallResult {
        val timeMillis = stamp.next()
        val signature = AmsSignature.compute(
            uuid = identity.uuid,
            appKey = identity.appKey,
            secret = identity.secret,
            timeMillis = timeMillis,
            moveCard = identity.moveCard,
        )
        val key = AmsCrypto.deriveAmsKey(timeMillis, identity.secret)
        val body = if (params != null) {
            AmsCrypto.encryptAmsHex(params, key).toByteArray(Charsets.US_ASCII)
        } else {
            ByteArray(0)
        }
        val request = Request.Builder()
            .url("$base/$endpoint/v3/$timeMillis/$signature.rs")
            .header("appKey", identity.appKey)
            .header("uuid", identity.uuid)
            .header("User-Agent", identity.userAgent)
            .header("Accept", "text/html, image/gif, image/jpeg, *; q=.2, */*; q=.2")
            .header("Accept-Charset", "utf-8")
            .apply { if (token.isNotEmpty()) header("Authorization", token) }
            .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()

        val response = try {
            http.newCall(request).execute()
        } catch (error: Exception) {
            return CallResult.Failed("transport:${error.javaClass.simpleName}", error)
        }
        response.use {
            val text = runCatching { it.body?.string().orEmpty() }.getOrDefault("")
            if (!it.isSuccessful) return CallResult.Failed("http_${it.code}")
            if (text.isBlank()) return CallResult.Failed("empty_response")
            val decoded = if (text.trimStart().startsWith("{")) {
                text
            } else {
                runCatching { AmsCrypto.decryptAmsHex(text, key) }
                    .getOrElse { return CallResult.Failed("response_not_decryptable") }
            }
            val root = runCatching { IrisJson.parseToJsonElement(decoded).jsonObject }
                .getOrElse { return CallResult.Failed("response_not_json") }
            val data = runCatching { root["data"]!!.jsonObject }.getOrDefault(JsonObject(emptyMap()))
            return CallResult.Ok(
                Envelope(
                    code = root.scalar("code"),
                    message = root.scalar("msg"),
                    data = data,
                ),
            )
        }
    }

    private fun resolveRegionId(base: String, isoCode: String): String {
        AmsRegions.all.firstOrNull { it.base == base }?.let { return it.id }
        return when (isoCode.uppercase()) {
            "RU", "BY", "KZ", "UA" -> "ru"
            "CN", "HK", "TW", "JP", "KR", "SG", "IN", "VN", "TH", "ID" -> "as"
            "US", "CA", "MX" -> "na"
            "BR", "AR", "CL", "CO", "PE" -> "sa"
            else -> "eu"
        }
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = IrisTls.clientBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

internal fun JsonObject.scalar(key: String): String {
    val element: JsonElement = this[key] ?: return ""
    return when (element) {
        is JsonPrimitive -> element.content
        else -> ""
    }
}

internal data class JwtClaims(val expiresAt: Long, val isoCode: String) {
    companion object {
        fun parse(token: String): JwtClaims {
            val parts = token.split('.')
            if (parts.size < 2) return JwtClaims(0, "")
            val payload = runCatching {
                val normalized = parts[1].replace('-', '+').replace('_', '/')
                Base64.getDecoder().decode(normalized.padEnd((normalized.length + 3) / 4 * 4, '='))
            }.getOrNull() ?: return JwtClaims(0, "")
            val json = runCatching {
                IrisJson.parseToJsonElement(String(payload, Charsets.UTF_8)).jsonObject
            }.getOrNull() ?: return JwtClaims(0, "")
            return JwtClaims(
                expiresAt = json.scalar("exp").toLongOrNull() ?: 0,
                isoCode = json.scalar("isoCode"),
            )
        }
    }
}

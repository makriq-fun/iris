package com.makriq.iris.protocol.rps

import com.makriq.iris.protocol.crypto.AmsCrypto
import com.makriq.iris.protocol.crypto.RsaKeyWrap
import com.makriq.iris.protocol.randomAsciiKey
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

enum class StreamQuality(val wire: String) {
    HD("Main"),
    SD("Extra1"),
}

enum class PtzDirection { UP, DOWN, LEFT, RIGHT, ZOOM_IN, ZOOM_OUT }

data class MountInfo(
    val sessionId: Long,
    val sessionHex: String,
    val communicateKey: String,
    val claim: JsonObject,
    val vekey1: String,
)

data class RecordingEntry(
    val fileName: String,
    val startTime: String,
    val endTime: String,
    val durationSeconds: Int,
    val channel: Int,
    val fileLength: Long,
) {
    val isMotion: Boolean get() = fileName.contains("[M]", ignoreCase = true)
    val isContinuous: Boolean get() = fileName.contains("[R]", ignoreCase = true)
}

object Rps {
    const val LOGIN_CMD = 0x03E8
    const val LOGIN_RESPONSE_CMD = 0x03E9
    const val KEEPALIVE_CMD = 0x03EE
    const val KEEPALIVE_RESPONSE_CMD = 0x03EF
    const val PTZ_CMD = 0x0578
    const val PTZ_RESPONSE_CMD = 0x0579
    const val MEDIA_CMD = 0x0582
    const val MEDIA_RESPONSE_CMD = 0x0583
    const val DATA_CMD = 0x0584
    const val CLAIM_CMD = 0x0585
    const val CLAIM_RESPONSE_CMD = 0x0586
    const val PLAYBACK_CONTROL_CMD = 0x058C
    const val PLAYBACK_CLAIM_CMD = 0x0590
    const val PLAYBACK_RESPONSE_CMD = 0x0591
    const val FILE_QUERY_CMD = 0x05A0
    const val FILE_QUERY_RESPONSE_CMD = 0x05A1

    const val CLAIM_SESSION_ID: Long = 0x1869F
    const val CLAIM_MSG_ID: Long = 0x30
    const val LOGIN_MSG_ID: Long = 0x38
    const val LOGIN_UNK = 0x63
    const val MEDIA_MSG_ID: Long = 104

    const val LOGIN_TYPE = "DVRIP-FutureHome"
    const val LOGIN_USER_AGENT = "Funv1.6.4f-And32-wR5qH796Ky8D03r"
    const val LOGIN_TRANSPORT_KEY = "dashoiahfarqdasr"

    fun sessionHex(id: Long, width: Int = 10): String =
        "0x" + id.toString(16).padStart(width, '0')
}

internal data class LoginFrame(
    val text: String,
    val communicateKey: String,
    val vekey1: String,
)

private fun JsonObject.bool(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.content == "1") } ?: false

private fun JsonObject.str(key: String): String =
    (this[key] as? JsonPrimitive)?.content.orEmpty()

private fun JsonObject.obj(key: String): JsonObject =
    runCatching { this[key]!!.jsonObject }.getOrNull() ?: JsonObject(emptyMap())

internal object Payloads {

    fun claim(claimRandomA: String, sessionHex: String, quality: StreamQuality): String =
        buildJsonObject {
            put("Name", "OPMonitor")
            put(
                "OPMonitor",
                buildJsonObject {
                    put("Action", "Claim")
                    put(
                        "Parameter",
                        buildJsonObject {
                            put("Channel", 0)
                            put("CombinMode", "NONE")
                            put("StreamType", quality.wire)
                            put("TransMode", "TCP")
                        },
                    )
                },
            )
            put("DHParameter", buildJsonObject { put("RandomStrA", claimRandomA) })
            put("SessionID", sessionHex)
        }.toString()

    fun login(
        claim: JsonObject,
        cloudId: String,
        adminToken: String,
        userAgent: String = Rps.LOGIN_USER_AGENT,
    ): LoginFrame {
        val loginFlags = claim.obj("LoginEncryptionType")
        val dataFlags = claim.obj("DataEncryptionType")
        val tokenDh = loginFlags.bool("TOKEN_DH")
        val dataEncryption = dataFlags.bool("AES") || dataFlags.bool("AESV2") || dataFlags.bool("VEKEY1")

        val communicateKey = if (dataEncryption) randomAsciiKey(16) else ""
        val vekey1 = randomAsciiKey(64)
        val username = AdminTokenUsername.derive(cloudId, adminToken) ?: randomAsciiKey(16)
        val rsaPublicKey = claim.str("PublicKey")
        val encryptAlgo = claim.str("EncryptAlgo")

        val inner = buildJsonObject {
            put("EncryptType", if (tokenDh) "TOKEN_DH" else "TOKEN")
            put("LoginType", Rps.LOGIN_TYPE)
            put("UserName", username)
            put("PassWord", "")
            if (dataEncryption && communicateKey.isNotEmpty()) {
                val wrapped = if (encryptAlgo.equals("RSA_V1.5", ignoreCase = true) && rsaPublicKey.isNotEmpty()) {
                    RsaKeyWrap.encryptHex(communicateKey, rsaPublicKey)
                } else {
                    null
                }
                put("CommunicateKey", wrapped ?: communicateKey)
            }
            if (userAgent.isNotEmpty()) put("User-Agent", userAgent)
        }.toString()

        val text = if (dataEncryption) {
            AmsCrypto.encryptCbcZeroPadBase64(inner.toByteArray(Charsets.UTF_8), Rps.LOGIN_TRANSPORT_KEY)
        } else {
            inner
        }
        return LoginFrame(text, communicateKey, vekey1)
    }

    fun opMonitorStart(quality: StreamQuality, sessionHex: String, vekey1: String): String =
        buildJsonObject {
            put("Name", "OPMonitor")
            put(
                "OPMonitor",
                buildJsonObject {
                    put("Action", "Start")
                    put(
                        "Parameter",
                        buildJsonObject {
                            put("Channel", 0)
                            put("CombinMode", if (quality == StreamQuality.HD) "CONNECT_ALL" else "NONE")
                            put("StreamType", quality.wire)
                            put("TransMode", "TCP")
                            if (vekey1.isNotEmpty()) put("VEKEY1", vekey1)
                        },
                    )
                },
            )
            put("SessionID", sessionHex)
        }.toString()

    fun opMonitorStartChannelOnly(sessionRandom: String): String = buildJsonObject {
        put("Name", "OPMonitor")
        put(
            "OPMonitor",
            buildJsonObject {
                put("Action", "Start")
                put("Parameter", buildJsonObject { put("Channel", 0) })
            },
        )
        put("SessionID", sessionRandom)
    }.toString()

    fun plainClaimStart(quality: StreamQuality, sessionHex: String): String = buildJsonObject {
        put("Name", "OPMonitor")
        put(
            "OPMonitor",
            buildJsonObject {
                put("Action", "Claim")
                put("Action1", "Start")
                put(
                    "Parameter",
                    buildJsonObject {
                        put("Channel", 0)
                        put("CombinMode", "NONE")
                        put("StreamType", quality.wire)
                        put("TransMode", "TCP")
                    },
                )
            },
        )
        put("SessionID", sessionHex)
    }.toString()

    fun optUpData(sessionHex: String, type: Int = 8, specificType: String = "wifi/elect"): String =
        buildJsonObject {
            put("Name", "OPTUpData")
            put(
                "OPTUpData",
                buildJsonObject {
                    put("UpLoadDataType", type)
                    put("SpecificType", specificType)
                },
            )
            put("SessionID", sessionHex)
        }.toString()

    fun namedSessionFirst(name: String, sessionHex: String): String = buildJsonObject {
        put("SessionID", sessionHex)
        put("Name", name)
    }.toString()

    fun namedSession(name: String, sessionHex: String): String = buildJsonObject {
        put("Name", name)
        put("SessionID", sessionHex)
    }.toString()

    /** Horizontal motor commands are inverted relative to the image on XM/iCSee firmware. */
    fun ptzCommand(direction: PtzDirection): String = when (direction) {
        PtzDirection.UP -> "DirectionUp"
        PtzDirection.DOWN -> "DirectionDown"
        PtzDirection.LEFT -> "DirectionRight"
        PtzDirection.RIGHT -> "DirectionLeft"
        PtzDirection.ZOOM_IN -> "ZoomTileIn"
        PtzDirection.ZOOM_OUT -> "ZoomTileOut"
    }

    fun ptz(direction: PtzDirection, sessionId: Long, step: Int, preset: Int): String =
        buildJsonObject {
            put("Name", "OPPTZControl")
            put(
                "OPPTZControl",
                buildJsonObject {
                    put("Command", ptzCommand(direction))
                    put(
                        "Parameter",
                        buildJsonObject {
                            put("AUX", buildJsonObject { put("Number", 0); put("Status", "On") })
                            put("Channel", 0)
                            put("MenuOpts", "Enter")
                            put(
                                "POINT",
                                buildJsonObject {
                                    put("bottom", 0); put("left", 0); put("right", 0); put("top", 0)
                                },
                            )
                            put("Pattern", "SetBegin")
                            put("Preset", preset)
                            put("Step", step.coerceIn(1, 8))
                            put("Tour", 0)
                        },
                    )
                },
            )
            put("SessionID", Rps.sessionHex(sessionId))
        }.toString()

    fun fileQuery(beginTime: String, endTime: String): String = buildJsonObject {
        put("Name", "OPFileQuery")
        put(
            "OPFileQuery",
            buildJsonObject {
                put("BeginTime", beginTime)
                put("EndTime", endTime)
                put("Channel", 0)
                put("DriverTypeMask", "0x0000FFFF")
                put("StreamType", "0x00000000")
                put("Event", "*")
                put("Type", "h264")
            },
        )
    }.toString()

    fun playback(
        action: String,
        recording: RecordingEntry,
        startTime: String,
        endTime: String,
        sessionIdText: String,
        vekey1: String = "",
    ): String = buildJsonObject {
        put("Name", "OPPlayBack")
        put(
            "OPPlayBack",
            buildJsonObject {
                put("Action", action)
                put(
                    "Parameter",
                    buildJsonObject {
                        put("PlayMode", "ByTime")
                        put("FileName", PLAYBACK_PLACEHOLDER)
                        put("Channel", recording.channel)
                        put("StreamType", 0)
                        put("Value", 0)
                        put("TransMode", "TCP")
                        put("IntelligentPlayBackEvent", "ALL")
                        put("IntelligentPlayBackSpeed", 0)
                        if (action == "Start" && vekey1.isNotEmpty()) put("VEKEY1", vekey1)
                    },
                )
                put("StartTime", startTime)
                put("EndTime", endTime)
            },
        )
        put("SessionID", sessionIdText)
    }.toString()

    const val PLAYBACK_PLACEHOLDER = "/idea0/2015-10-20/001/00.00.00-00.00.09[H][@bff][0].h264"
}

object AdminTokenUsername {
    fun derive(cloudId: String, adminToken: String): String? {
        if (cloudId.length < 16 || adminToken.isBlank()) return null
        val key = cloudId.toByteArray(Charsets.UTF_8).copyOf(16).reversedArray()
        val plain = AmsCrypto.decryptTokenBase64(adminToken, key) ?: return null
        return runCatching { String(plain, Charsets.UTF_8).trim() }
            .getOrElse { String(plain, Charsets.ISO_8859_1).trim() }
            .takeIf { it.isNotEmpty() }
    }
}

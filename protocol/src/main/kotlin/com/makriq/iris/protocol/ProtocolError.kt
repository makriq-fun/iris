package com.makriq.iris.protocol

import kotlinx.serialization.json.Json

internal val IrisJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
    encodeDefaults = true
    coerceInputValues = true
}

class IrisProtocolException(
    val stage: Stage,
    val reason: String,
    cause: Throwable? = null,
) : Exception("$stage: $reason", cause) {

    enum class Stage {
        TRANSPORT,
        SIGNATURE,
        LOGIN,
        DEVICE_LIST,
        STATUS,
        RELAY,
        HANDSHAKE,
        CLAIM,
        DEVICE_LOGIN,
        MEDIA,
        ALARM,
        RECORDINGS,
        PLAYBACK,
        PTZ,
        TIMEOUT,
    }
}

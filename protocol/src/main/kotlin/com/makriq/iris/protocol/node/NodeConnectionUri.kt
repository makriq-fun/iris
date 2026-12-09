package com.makriq.iris.protocol.node

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Connection descriptor for an Iris Node server.
 *
 * Canonical URI format:
 * `iris://node?url=https%3A%2F%2F1.2.3.4%3A8443&token=...&pin=...`
 *
 * `pin` is an optional Base64 SPKI SHA-256 fingerprint for self-signed TLS certificates
 * (allowing secure HTTPS directly by VPS IP without a domain name).
 */
data class NodeConnectionUri(
    val baseUrl: String,
    val token: String,
    val tlsPin: String? = null,
) {
    fun toUriString(): String {
        val params = buildList {
            add("url=${encode(normalizeBaseUrl(baseUrl))}")
            add("token=${encode(token.trim())}")
            tlsPin?.trim()?.takeIf { it.isNotEmpty() }?.let { add("pin=${encode(it)}") }
        }
        return "iris://node?${params.joinToString("&")}"
    }

    companion object {
        fun parse(raw: String): NodeConnectionUri? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("iris://", ignoreCase = true)) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!uri.host.equals("node", ignoreCase = true)) return null
            val query = uri.rawQuery ?: return null
            val params = parseQuery(query)
            val url = params["url"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val token = params["token"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val pin = params["pin"]?.trim()?.takeIf { it.isNotEmpty() }
            return NodeConnectionUri(
                baseUrl = normalizeBaseUrl(url),
                token = token,
                tlsPin = pin,
            )
        }

        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
            return withScheme.trimEnd('/')
        }

        fun toWebSocketUrl(baseUrl: String, pathAndQuery: String): String {
            val normalized = normalizeBaseUrl(baseUrl)
            val wsBase = when {
                normalized.startsWith("https://", ignoreCase = true) ->
                    "wss://" + normalized.removePrefix("https://").removePrefix("HTTPS://")
                normalized.startsWith("http://", ignoreCase = true) ->
                    "ws://" + normalized.removePrefix("http://").removePrefix("HTTP://")
                else -> "wss://$normalized"
            }
            val cleanPath = if (pathAndQuery.startsWith("/")) pathAndQuery else "/$pathAndQuery"
            return wsBase + cleanPath
        }

        private fun parseQuery(rawQuery: String): Map<String, String> = buildMap {
            for (part in rawQuery.split('&')) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = decode(part.substring(0, eq))
                val value = decode(part.substring(eq + 1))
                put(key, value)
            }
        }

        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
        private fun decode(value: String): String = URLDecoder.decode(value, "UTF-8")
    }
}

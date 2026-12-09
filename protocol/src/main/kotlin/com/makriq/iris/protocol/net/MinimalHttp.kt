package com.makriq.iris.protocol.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Minimal HTTP/1.1 client for vendor relay-selection hops addressed by IP.
 * Vendor access servers expect minimal headers and serve certificates without IP SANs.
 */
object MinimalHttp {

    fun post(
        url: String,
        body: String,
        timeoutMs: Int = 12_000,
        relaxedTls: Boolean = false,
    ): String {
        val parsed = parseUrl(url)
        val isHttps = parsed.scheme == "https"
        val socket = Socket()
        socket.use {
            socket.connect(InetSocketAddress(parsed.host, parsed.port), timeoutMs)
            socket.soTimeout = timeoutMs
            val stream: Socket = if (isHttps) {
                val factory = if (relaxedTls) relaxedContext().socketFactory else SSLContext.getDefault().socketFactory
                val ssl = factory.createSocket(socket, parsed.host, parsed.port, true) as SSLSocket
                val params = ssl.sslParameters
                params.endpointIdentificationAlgorithm = if (relaxedTls) null else "HTTPS"
                ssl.sslParameters = params
                ssl.startHandshake()
                ssl
            } else {
                socket
            }
            val payload = body.toByteArray(Charsets.UTF_8)
            val head = buildString {
                append("POST ${parsed.path} HTTP/1.1\r\n")
                append("Host: ${parsed.hostHeader}\r\n")
                append("Connection: close\r\n")
                append("Content-Length: ${payload.size}\r\n")
                append("\r\n")
            }
            val out = stream.getOutputStream()
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
            out.flush()

            val raw = readAll(BufferedInputStream(stream.getInputStream(), 16 * 1024))
            return decodeBody(raw).toString(Charsets.UTF_8)
        }
    }

    private fun readAll(input: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream(8 * 1024)
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            out.write(buffer, 0, read)
            if (out.size() > 4 * 1024 * 1024) break
        }
        return out.toByteArray()
    }

    private fun decodeBody(raw: ByteArray): ByteArray {
        val separator = indexOf(raw, byteArrayOf(13, 10, 13, 10))
        if (separator < 0) return raw
        val headerText = String(raw, 0, separator, Charsets.ISO_8859_1)
        val bodyStart = separator + 4
        val headers = headerText.split("\r\n").drop(1)
            .mapNotNull { line ->
                val idx = line.indexOf(':')
                if (idx <= 0) null else line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim()
            }
            .toMap()
        if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            return dechunk(raw, bodyStart)
        }
        val length = headers["content-length"]?.toIntOrNull()
        return if (length != null && bodyStart + length <= raw.size) {
            raw.copyOfRange(bodyStart, bodyStart + length)
        } else {
            raw.copyOfRange(bodyStart, raw.size)
        }
    }

    private fun dechunk(raw: ByteArray, start: Int): ByteArray {
        val out = ByteArrayOutputStream(raw.size)
        var pos = start
        while (pos < raw.size) {
            val lineEnd = indexOf(raw, byteArrayOf(13, 10), pos)
            if (lineEnd < 0) break
            val sizeText = String(raw, pos, lineEnd - pos, Charsets.ISO_8859_1)
                .substringBefore(';').trim()
            val size = sizeText.toIntOrNull(16) ?: break
            pos = lineEnd + 2
            if (size == 0 || pos + size > raw.size) break
            out.write(raw, pos, size)
            pos += size + 2
        }
        return out.toByteArray()
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int = 0): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in from..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private data class ParsedUrl(
        val scheme: String,
        val host: String,
        val port: Int,
        val path: String,
        val hostHeader: String,
    )

    private fun parseUrl(url: String): ParsedUrl {
        val schemeEnd = url.indexOf("://")
        require(schemeEnd > 0) { "URL without scheme: $url" }
        val scheme = url.substring(0, schemeEnd).lowercase()
        val rest = url.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        val path = if (slash >= 0) rest.substring(slash) else "/"
        val defaultPort = if (scheme == "https") 443 else 80
        val host = authority.substringBefore(':')
        val port = authority.substringAfter(':', "").toIntOrNull() ?: defaultPort
        return ParsedUrl(scheme, host, port, path, authority)
    }

    private fun relaxedContext(): SSLContext {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
        }
    }
}

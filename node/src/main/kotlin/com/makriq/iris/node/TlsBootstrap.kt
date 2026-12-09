package com.makriq.iris.node

import com.makriq.iris.protocol.net.IrisTls
import org.slf4j.LoggerFactory
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate

data class TlsMaterial(
    val keyStore: KeyStore,
    val keyAlias: String,
    val password: String,
    val spkiPin: String,
)

/**
 * Loads or generates a self-signed ECDSA PKCS12 TLS certificate via JDK `keytool`
 * and computes its Base64 SPKI SHA-256 pin for zero-domain VPS certificate pinning.
 */
object TlsBootstrap {

    private val log = LoggerFactory.getLogger(TlsBootstrap::class.java)
    const val KEY_ALIAS = "iris-node"

    fun ensureLoaded(config: TlsConfig): TlsMaterial {
        val ksFile = File(config.keystorePath)
        if (!ksFile.exists()) {
            ksFile.parentFile?.mkdirs()
            generateKeystore(ksFile, config.keystorePassword, config.sanHosts)
        }
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            ksFile.inputStream().use { load(it, config.keystorePassword.toCharArray()) }
        }
        val cert = keyStore.getCertificate(KEY_ALIAS) as? X509Certificate
            ?: error("Keystore ${ksFile.absolutePath} does not contain X509 certificate '$KEY_ALIAS'")
        val pin = IrisTls.pin(cert)
        return TlsMaterial(
            keyStore = keyStore,
            keyAlias = KEY_ALIAS,
            password = config.keystorePassword,
            spkiPin = pin,
        )
    }

    fun readPinIfPresent(config: TlsConfig): String? {
        if (!config.enabled) return null
        val ksFile = File(config.keystorePath)
        if (!ksFile.exists()) return null
        return runCatching { ensureLoaded(config).spkiPin }.getOrNull()
    }

    private fun generateKeystore(target: File, password: String, sanHosts: List<String>) {
        val sanParts = buildList {
            add("DNS:localhost")
            add("IP:127.0.0.1")
            for (raw in sanHosts) {
                val host = raw.trim()
                if (host.isEmpty()) continue
                if (isIpLiteral(host)) add("IP:$host") else add("DNS:$host")
            }
        }.distinct()

        val keytool = resolveKeytool()
        val cmd = listOf(
            keytool,
            "-genkeypair",
            "-alias", KEY_ALIAS,
            "-keyalg", "EC",
            "-groupname", "secp256r1",
            "-sigalg", "SHA256withECDSA",
            "-validity", "3650",
            "-storetype", "PKCS12",
            "-keystore", target.absolutePath,
            "-storepass", password,
            "-keypass", password,
            "-dname", "CN=iris-node,O=Iris",
            "-ext", "SAN=${sanParts.joinToString(",")}",
        )
        log.info("Generating self-signed TLS keystore at {}", target.absolutePath)
        val process = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exit = process.waitFor()
        if (exit != 0) {
            error("keytool failed (exit=$exit): $output")
        }
        runCatching {
            target.setReadable(false, false)
            target.setReadable(true, true)
            target.setWritable(false, false)
            target.setWritable(true, true)
        }
    }

    private fun resolveKeytool(): String {
        val javaHome = System.getProperty("java.home")
        if (!javaHome.isNullOrBlank()) {
            val candidate = File(javaHome, "bin/keytool")
            if (candidate.exists()) return candidate.absolutePath
        }
        return "keytool"
    }

    private fun isIpLiteral(value: String): Boolean {
        if (':' in value) return true // IPv6
        val parts = value.split('.')
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }
}

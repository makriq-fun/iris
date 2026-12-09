package com.makriq.iris.protocol.net

import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS policy for iCSee vendor backends.
 *
 * Account APIs validate against system roots normally. Status (`pub-status.secu100.net:7605`)
 * and alarm (`*:6502`) services use expired / self-signed certificates, so we pin their exact
 * SPKI SHA-256 leaf keys rather than disabling TLS verification globally.
 */
object IrisTls {

    private const val STATUS_PIN = "/Gw1ruPce03hj5gdNwO0tmSovEqX7pWJtsGkrMGR/tA="
    private const val ALARM_PIN = "4odHtDt/+HTYXvVQSJFlc1yi2GBEia9KUs5jkR+9yIQ="

    private val PIN_ONLY_HOSTS = setOf(
        "access-pms.secu100.net",
        "45.255.134.177",
        "165.154.179.103",
    )

    val pins: Set<String> = setOf(STATUS_PIN, ALARM_PIN)

    fun clientBuilder(): OkHttpClient.Builder {
        val trust = pinnedTrust()
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(trust), null)
        return OkHttpClient.Builder()
            .sslSocketFactory(context.socketFactory, trust)
            .hostnameVerifier(nameVerifier())
    }

    private fun pinnedTrust(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val system = factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: error("No system X509TrustManager available")
        return PinnedTrust(system)
    }

    private fun nameVerifier(): HostnameVerifier = HostnameVerifier { host, session ->
        if (host !in PIN_ONLY_HOSTS) {
            HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)
        } else {
            val leaf = runCatching { session.peerCertificates.firstOrNull() }.getOrNull()
            leaf is X509Certificate && pin(leaf) in pins
        }
    }

    fun pin(certificate: X509Certificate): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded),
    )

    private class PinnedTrust(private val delegate: X509TrustManager) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
            delegate.checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val strict = runCatching { delegate.checkServerTrusted(chain, authType) }
            if (strict.isSuccess) return
            if (chain.isNotEmpty() && pin(chain[0]) in pins) return
            throw CertificateException(
                "Untrusted chain, presented pin ${chain.firstOrNull()?.let { pin(it) }}",
                strict.exceptionOrNull(),
            )
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
    }
}

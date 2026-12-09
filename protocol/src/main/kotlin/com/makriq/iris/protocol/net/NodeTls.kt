package com.makriq.iris.protocol.net

import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS builder for connecting to an Iris Node server.
 *
 * - Without [tlsPin]: enforces normal system CA + hostname validation (for domains / Let's Encrypt).
 * - With [tlsPin]: trusts ONLY certificates whose leaf SPKI SHA-256 matches [tlsPin] (allowing
 *   strong MITM-proof TLS directly over a bare VPS IP address with a self-signed certificate).
 */
object NodeTls {

    fun clientBuilder(
        tlsPin: String? = null,
        bearerToken: String? = null,
    ): OkHttpClient.Builder {
        val builder = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)

        val cleanPin = tlsPin?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPin != null) {
            val trust = PinnedLeafTrustManager(cleanPin)
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf<TrustManager>(trust), null)
            builder.sslSocketFactory(sslContext.socketFactory, trust)
            builder.hostnameVerifier(
                HostnameVerifier { _, session ->
                    val leaf = runCatching { session.peerCertificates.firstOrNull() }.getOrNull()
                    leaf is X509Certificate && IrisTls.pin(leaf) == cleanPin
                },
            )
        } else {
            // Standard system trust & default hostname verifier
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            val system = factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            if (system != null) {
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, arrayOf<TrustManager>(system), null)
                builder.sslSocketFactory(sslContext.socketFactory, system)
                builder.hostnameVerifier(HttpsURLConnection.getDefaultHostnameVerifier())
            }
        }

        val cleanToken = bearerToken?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanToken != null) {
            builder.addInterceptor { chain ->
                val req = chain.request()
                if (req.header("Authorization") != null) {
                    chain.proceed(req)
                } else {
                    chain.proceed(
                        req.newBuilder()
                            .header("Authorization", "Bearer $cleanToken")
                            .build(),
                    )
                }
            }
        }

        return builder
    }

    private class PinnedLeafTrustManager(private val expectedPin: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            throw CertificateException("Client auth not supported")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val leaf = chain.firstOrNull()
                ?: throw CertificateException("Empty server certificate chain")
            val actual = IrisTls.pin(leaf)
            if (actual != expectedPin) {
                throw CertificateException("Iris Node TLS pin mismatch: got $actual")
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

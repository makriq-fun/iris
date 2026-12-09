package com.makriq.iris.protocol.crypto

import com.makriq.iris.protocol.hexToBytesOrNull
import com.makriq.iris.protocol.toHex
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

object RsaKeyWrap {

    fun encryptHex(value: String, publicKey: String): String? {
        val key = parse(publicKey) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.doFinal(value.toByteArray(Charsets.UTF_8)).toHex().uppercase()
        }.getOrNull()
    }

    private fun parse(publicKey: String): PublicKey? {
        val text = publicKey.trim()
        if (text.isEmpty()) return null
        if (',' in text) {
            val (modulus, exponent) = text.split(',', limit = 2)
            return runCatching {
                KeyFactory.getInstance("RSA").generatePublic(
                    RSAPublicKeySpec(
                        BigInteger(modulus.trim(), 16),
                        BigInteger(exponent.trim(), 16),
                    ),
                )
            }.getOrNull()
        }
        val der = when {
            text.contains("BEGIN") -> text
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("\\s".toRegex(), "")
                .let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }

            else -> text.hexToBytesOrNull()
        } ?: return null
        return runCatching {
            KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
        }.getOrNull()
    }
}

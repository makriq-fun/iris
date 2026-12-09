package com.makriq.iris.protocol.crypto

import com.makriq.iris.protocol.hexToBytesOrNull
import com.makriq.iris.protocol.toHex
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object AmsCrypto {

    private val ZERO_IV = IvParameterSpec(ByteArray(16))

    fun deriveAmsKey(timeMillis: String, secret: String): String {
        val half = timeMillis.length / 2
        val base = timeMillis.substring(half) + secret
        return if (base.length < 16) {
            base + (0 until (16 - base.length)).joinToString("")
        } else {
            base.take(16)
        }
    }

    fun encryptAmsHex(plainText: String, key: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(key))
        return cipher.doFinal(plainText.toByteArray(Charsets.UTF_8)).toHex().uppercase()
    }

    fun decryptAmsHex(hexText: String, key: String): String {
        val raw = hexText.hexToBytesOrNull() ?: return ""
        if (raw.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(key))
        return String(cipher.doFinal(raw), Charsets.UTF_8)
    }

    fun decryptTokenBase64(token: String, keyBytes: ByteArray): ByteArray? {
        if (keyBytes.size != 16) return null
        val ciphertext = runCatching { Base64.getDecoder().decode(token.trim()) }.getOrNull() ?: return null
        if (ciphertext.isEmpty() || ciphertext.size % 16 != 0) return null
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"))
        val plain = runCatching { cipher.doFinal(ciphertext) }.getOrNull() ?: return null
        return plain.trimTrailingZeroes()
    }

    fun encryptCbcZeroPadBase64(raw: ByteArray, keyText: String): String {
        val key = keyText.toByteArray(Charsets.UTF_8)
        require(key.size == 16 || key.size == 24 || key.size == 32) {
            "Invalid AES key length: ${key.size}"
        }
        if (raw.isEmpty()) return ""
        val padded = raw.copyOf(((raw.size + 15) / 16) * 16)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), ZERO_IV)
        return Base64.getEncoder().encodeToString(cipher.doFinal(padded))
    }

    fun decryptCbcZeroPadBase64(rawText: String, keyText: String): ByteArray {
        val key = keyText.toByteArray(Charsets.UTF_8)
        if (key.size != 16 && key.size != 24 && key.size != 32) return ByteArray(0)
        val ciphertext = runCatching {
            Base64.getMimeDecoder().decode(rawText.trim())
        }.getOrNull() ?: return ByteArray(0)
        if (ciphertext.isEmpty() || ciphertext.size % 16 != 0) return ByteArray(0)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), ZERO_IV)
        val plain = runCatching { cipher.doFinal(ciphertext) }.getOrNull() ?: return ByteArray(0)
        return plain.trimTrailingZeroes()
    }

    private fun secretKey(key: String): SecretKeySpec {
        val bytes = key.toByteArray(Charsets.UTF_8)
        require(bytes.size == 16) { "AMS AES key must be 16 bytes, got ${bytes.size}" }
        return SecretKeySpec(bytes, "AES")
    }

    private fun ByteArray.trimTrailingZeroes(): ByteArray {
        var end = size
        while (end > 0 && this[end - 1].toInt() == 0) end--
        return if (end == size) this else copyOf(end)
    }
}

package com.makriq.iris.protocol

import java.security.MessageDigest
import java.security.SecureRandom

private val RANDOM = SecureRandom()
private const val AGENT_ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyz"
private const val ASCII_KEY_ALPHABET =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = digits[v ushr 4]
        out[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(out)
}

fun String.hexToBytesOrNull(): ByteArray? {
    val clean = filterNot { it.isWhitespace() }
    if (clean.length % 2 != 0) return null
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
        val hi = clean[i * 2].digitToIntOrNull(16) ?: return null
        val lo = clean[i * 2 + 1].digitToIntOrNull(16) ?: return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

fun md5(vararg chunks: ByteArray): ByteArray {
    val digest = MessageDigest.getInstance("MD5")
    chunks.forEach(digest::update)
    return digest.digest()
}

fun randomAgentToken(length: Int = 32): String = randomFrom(AGENT_ALPHABET, length)

fun buildClientToken(prefix: String = "c_", length: Int = 24): String =
    prefix + randomFrom(AGENT_ALPHABET, length)

fun randomAsciiKey(length: Int = 16): String = randomFrom(ASCII_KEY_ALPHABET, length)

private fun randomFrom(alphabet: String, length: Int): String {
    val chars = CharArray(length)
    repeat(length) { chars[it] = alphabet[RANDOM.nextInt(alphabet.length)] }
    return String(chars)
}

fun ByteArray.readU16Le(offset: Int): Int =
    (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

fun ByteArray.readU24Le(offset: Int): Int =
    (this[offset].toInt() and 0xFF) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        ((this[offset + 2].toInt() and 0xFF) shl 16)

fun ByteArray.readU32Le(offset: Int): Long =
    (this[offset].toLong() and 0xFF) or
        ((this[offset + 1].toLong() and 0xFF) shl 8) or
        ((this[offset + 2].toLong() and 0xFF) shl 16) or
        ((this[offset + 3].toLong() and 0xFF) shl 24)

fun writeU16Le(value: Int): ByteArray = byteArrayOf(
    (value and 0xFF).toByte(),
    ((value ushr 8) and 0xFF).toByte(),
)

fun writeU32Le(value: Long): ByteArray = byteArrayOf(
    (value and 0xFF).toByte(),
    ((value ushr 8) and 0xFF).toByte(),
    ((value ushr 16) and 0xFF).toByte(),
    ((value ushr 24) and 0xFF).toByte(),
)

fun ByteArray.startsWithAnnexB(offset: Int = 0): Boolean {
    if (size - offset >= 4 &&
        this[offset].toInt() == 0 &&
        this[offset + 1].toInt() == 0 &&
        this[offset + 2].toInt() == 0 &&
        this[offset + 3].toInt() == 1
    ) {
        return true
    }
    return size - offset >= 3 &&
        this[offset].toInt() == 0 &&
        this[offset + 1].toInt() == 0 &&
        this[offset + 2].toInt() == 1
}

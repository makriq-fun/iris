package com.makriq.iris.protocol.crypto

import com.makriq.iris.protocol.toHex
import java.security.MessageDigest

object AmsSignature {

    fun compute(
        uuid: String,
        appKey: String,
        secret: String,
        timeMillis: String,
        moveCard: Int = 2,
    ): String {
        val source = (uuid + appKey + secret + timeMillis).toByteArray(Charsets.UTF_8)
        val changed = changeBytes(source, moveCard)
        val merged = mergeBytes(source, changed)
        return MessageDigest.getInstance("MD5").digest(merged).toHex()
    }

    private fun changeBytes(source: ByteArray, moveCard: Int): ByteArray {
        val values = source.copyOf()
        val length = values.size
        for (idx in 0 until length) {
            val reverseIdx = length - (idx + 1)
            val left = values[idx].toInt() and 0xFF
            val right = values[reverseIdx].toInt() and 0xFF
            val chosen = if (moveCard > 0 && (idx % moveCard) > ((length - idx) % moveCard)) {
                left
            } else {
                right
            }
            values[idx] = right.toByte()
            values[reverseIdx] = chosen.toByte()
        }
        return values
    }

    private fun mergeBytes(first: ByteArray, second: ByteArray): ByteArray {
        val merged = ByteArray(first.size * 2)
        val size = first.size
        for (idx in 0 until size) {
            merged[idx] = first[idx]
            merged[size * 2 - 1 - idx] = second[idx]
        }
        return merged
    }
}

class MillisStamp(private val now: () -> Long = System::currentTimeMillis) {
    private var counter = 0

    @Synchronized
    fun next(): String {
        counter += 1
        if (counter > 9_999_999) counter = 1
        return counter.toString().padStart(7, '0') + now()
    }
}

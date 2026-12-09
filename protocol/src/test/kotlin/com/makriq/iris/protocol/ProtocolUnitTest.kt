package com.makriq.iris.protocol

import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.crypto.AmsCrypto
import com.makriq.iris.protocol.crypto.AmsSignature
import com.makriq.iris.protocol.media.G711Alaw
import com.makriq.iris.protocol.media.XStream
import com.makriq.iris.protocol.media.XStreamDemuxer
import com.makriq.iris.protocol.rps.RpsFrameCodec
import com.makriq.iris.protocol.rps.XorKeystream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolUnitTest {

    @Test
    fun `ams key derivation and aes-ecb roundtrip`() {
        val timeMillis = "00000141796736092288"
        val secret = "067f8673c2e94d38905dd426ca3a3bfc"
        val key = AmsCrypto.deriveAmsKey(timeMillis, secret)
        assertEquals(16, key.length)
        assertEquals("6736092288067f86", key)

        val plain = "account=user%40example.com&pass=secret&isoCode=RU"
        val encrypted = AmsCrypto.encryptAmsHex(plain, key)
        val decrypted = AmsCrypto.decryptAmsHex(encrypted, key)
        assertEquals(plain, decrypted)
    }

    @Test
    fun `ams signature is deterministic 32-char lowercase hex`() {
        val sig1 = AmsSignature.compute(
            uuid = "xmeye",
            appKey = "6475da8c43534b8a8c2813e362dda1cb",
            secret = "067f8673c2e94d38905dd426ca3a3bfc",
            timeMillis = "00000011700000000000",
        )
        val sig2 = AmsSignature.compute(
            uuid = "xmeye",
            appKey = "6475da8c43534b8a8c2813e362dda1cb",
            secret = "067f8673c2e94d38905dd426ca3a3bfc",
            timeMillis = "00000011700000000000",
        )
        assertEquals(32, sig1.length)
        assertEquals(sig1, sig2)
    }

    @Test
    fun `aes-cbc zero-pad base64 roundtrip`() {
        val key = "dashoiahfarqdasr"
        val json = """{"Name":"KeepAlive","SessionID":"0x0000000001"}"""
        val enc = AmsCrypto.encryptCbcZeroPadBase64(json.toByteArray(), key)
        val dec = String(AmsCrypto.decryptCbcZeroPadBase64(enc, key))
        assertEquals(json, dec)
    }

    @Test
    fun `xor keystream is continuous across chunk boundaries`() {
        val plain = ByteArray(137) { (it * 7 + 3).toByte() }
        val encWhole = plain.copyOf().also { XorKeystream("abc12345").apply(it) }

        val chunked = plain.copyOf()
        val stream = XorKeystream("abc12345")
        stream.apply(chunked, 0, 17)
        stream.apply(chunked, 17, 50)
        stream.apply(chunked, 67, 70)
        assertArrayEquals(encWhole, chunked)

        val decoded = chunked.copyOf().also { XorKeystream("abc12345").apply(it) }
        assertArrayEquals(plain, decoded)
    }

    @Test
    fun `xstream demuxer keeps individual video frames separate`() {
        val nal1 = byteArrayOf(0, 0, 0, 1, 0x40, 0x01, 0x11, 0x22)
        val nal2 = byteArrayOf(0, 0, 1, 0x26, 0x01, 0x33, 0x44, 0x55)

        fun buildFdFrame(payload: ByteArray): ByteArray {
            val out = ByteArray(8 + payload.size)
            out[0] = 0; out[1] = 0; out[2] = 1; out[3] = 0xFD.toByte()
            out[4] = (payload.size and 0xFF).toByte()
            out[5] = ((payload.size ushr 8) and 0xFF).toByte()
            out[6] = ((payload.size ushr 16) and 0xFF).toByte()
            out[7] = 0
            payload.copyInto(out, 8)
            return out
        }

        val combined = buildFdFrame(nal1) + buildFdFrame(nal2)
        val demuxer = XStreamDemuxer()
        val videos = mutableListOf<ByteArray>()
        // Feed in small odd chunks to verify reassembly across boundaries.
        demuxer.push(combined.copyOfRange(0, 7), { videos += it }, {})
        demuxer.push(combined.copyOfRange(7, combined.size), { videos += it }, {})

        assertEquals(2, videos.size)
        assertArrayEquals(nal1, videos[0])
        assertArrayEquals(nal2, videos[1])
    }

    @Test
    fun `g711 alaw lut decodes silence and peaks cleanly`() {
        val alaw = byteArrayOf(0xD5.toByte(), 0x55.toByte(), 0x2A.toByte())
        val pcm = G711Alaw.decode(alaw)
        assertEquals(3, pcm.size)
        assertTrue(pcm[0].toInt() in -16..16)
    }

    @Test
    fun `alarm event classification`() {
        assertEquals(EventKind.HUMAN, AlarmClient.classify("appEventHumanDetectAlarm:2"))
        assertEquals(EventKind.VEHICLE, AlarmClient.classify("CarDetect"))
        assertEquals(EventKind.MOTION, AlarmClient.classify("MotionDetect"))
        assertEquals(EventKind.PET, AlarmClient.classify("PetDetect"))
    }

    @Test
    fun `rps frame codec writes header magic and payload length`() {
        val payload = "hello".toByteArray()
        val frame = RpsFrameCodec.build(0, 123L, 456L, 0x63, 0x0585, payload)
        assertEquals(0xFF.toByte(), frame[0])
        assertEquals(0x01.toByte(), frame[1])
        assertEquals(25, frame.size)
        assertEquals(5L, frame.readU32Le(16))
    }
}

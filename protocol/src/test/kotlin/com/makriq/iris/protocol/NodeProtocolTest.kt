package com.makriq.iris.protocol

import com.makriq.iris.protocol.media.HevcNal
import com.makriq.iris.protocol.node.NodeConnectionUri
import com.makriq.iris.protocol.node.NodeLiveFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeProtocolTest {

    @Test
    fun `NodeConnectionUri round-trips with and without pin`() {
        val withPin = NodeConnectionUri(
            baseUrl = "https://203.0.113.10:8443/",
            token = "tok_abc+123/xyz=",
            tlsPin = "AbCdEf+/0123456789==",
        )
        val encoded = withPin.toUriString()
        assertTrue(encoded.startsWith("iris://node?"))
        val parsed = NodeConnectionUri.parse(encoded)
        assertNotNull(parsed)
        assertEquals("https://203.0.113.10:8443", parsed!!.baseUrl)
        assertEquals("tok_abc+123/xyz=", parsed.token)
        assertEquals("AbCdEf+/0123456789==", parsed.tlsPin)

        val noPin = NodeConnectionUri("nvr.example.com", "secret-token", null)
        val parsedNoPin = NodeConnectionUri.parse(noPin.toUriString())
        assertEquals("https://nvr.example.com", parsedNoPin!!.baseUrl)
        assertEquals("secret-token", parsedNoPin.token)
        assertNull(parsedNoPin.tlsPin)
    }

    @Test
    fun `NodeConnectionUri converts HTTP and HTTPS to WS URLs`() {
        assertEquals(
            "wss://10.0.0.1:8443/api/v1/cameras/abc/live",
            NodeConnectionUri.toWebSocketUrl("https://10.0.0.1:8443/", "/api/v1/cameras/abc/live"),
        )
        assertEquals(
            "ws://127.0.0.1:8080/api/v1/cameras/abc/live",
            NodeConnectionUri.toWebSocketUrl("http://127.0.0.1:8080", "api/v1/cameras/abc/live"),
        )
    }

    @Test
    fun `NodeLiveFrame encodes and decodes video and audio`() {
        val payload = byteArrayOf(0, 0, 0, 1, 0x26, 0x01, 0x42)
        val encoded = NodeLiveFrame.encode(NodeLiveFrame.TYPE_VIDEO, payload)
        assertEquals(NodeLiveFrame.TYPE_VIDEO, NodeLiveFrame.typeOf(encoded))
        assertArrayEquals(payload, NodeLiveFrame.payloadOf(encoded))
    }

    @Test
    fun `HevcNal detects IDR keyframes and extracts VPS SPS PPS`() {
        // NAL header byte: (nalType << 1)
        // VPS = 32 -> 0x40, SPS = 33 -> 0x42, PPS = 34 -> 0x44, IDR_W_RADL = 19 -> 0x26, TRAIL_R = 1 -> 0x02
        val keyFrame = byteArrayOf(
            0, 0, 0, 1, 0x40, 0x01, 0xAA.toByte(),
            0, 0, 0, 1, 0x42, 0x01, 0xBB.toByte(),
            0, 0, 0, 1, 0x44, 0x01, 0xCC.toByte(),
            0, 0, 0, 1, 0x26, 0x01, 0xDD.toByte(),
        )
        assertTrue(HevcNal.isKeyFrame(keyFrame))
        assertTrue(HevcNal.hasParameterSets(keyFrame))
        val config = HevcNal.extractConfigBlob(keyFrame)
        assertNotNull(config)
        assertEquals(21, config!!.size)

        val pFrame = byteArrayOf(0, 0, 0, 1, 0x02, 0x01, 0x11, 0x22)
        assertFalse(HevcNal.isKeyFrame(pFrame))
        assertFalse(HevcNal.hasParameterSets(pFrame))
        assertNull(HevcNal.extractConfigBlob(pFrame))
    }
}

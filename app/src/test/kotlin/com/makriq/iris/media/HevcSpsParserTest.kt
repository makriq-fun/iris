package com.makriq.iris.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HevcSpsParserTest {

    @Test
    fun `parses real X6E-WEQ camera SPS cleanly using spec general_level_idc`() {
        val size = HevcSpsParser.findSize(CAMERA_ACCESS_UNIT)
        assertEquals(HevcSpsParser.VideoSize(640, 720), size)
    }

    @Test
    fun `extracts VPS and SPS config blob`() {
        val withVps = byteArrayOf(0, 0, 0, 1, 0x40, 0x01, 0x0C, 0x01, 0x00) + CAMERA_ACCESS_UNIT
        val config = HevcSpsParser.extractConfigBlob(withVps)
        assertNotNull(config)
        assertEquals(HevcSpsParser.VideoSize(640, 720), HevcSpsParser.findSize(config!!))
    }

    @Test
    fun `returns null when SPS is absent`() {
        assertNull(HevcSpsParser.findSize(byteArrayOf(0, 0, 0, 1, 0x26, 0x01, 0xAA.toByte(), 0xBB.toByte())))
    }

    private companion object {
        val CAMERA_SPS = byteArrayOf(
            0x42, 0x01, 0x01, 0x01, 0x60, 0x00, 0x00, 0x03, 0x00, 0x00, 0x03, 0x00, 0x00, 0x03, 0x00,
            0x00, 0x03, 0x00, 0x3F, 0xA0.toByte(), 0x05, 0x02, 0x00, 0xB4.toByte(), 0x7F, 0x9C.toByte(),
            0xBA.toByte(), 0xBC.toByte(), 0x12, 0xE0.toByte(), 0x80.toByte(), 0x00,
        )
        val CAMERA_ACCESS_UNIT = byteArrayOf(0, 0, 0, 1) + CAMERA_SPS
    }
}

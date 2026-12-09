package com.makriq.iris.data

import com.makriq.iris.protocol.ams.CameraDevice
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraOrderTest {

    private fun cam(serial: String, name: String = serial) = CameraDevice(
        serial = serial,
        name = name,
        shared = false,
        adminToken = "",
        serviceCodes = emptyMap(),
        ownerId = "",
        permissions = "",
        rawName = name,
    )

    @Test
    fun `apply preserves original order when saved order is empty`() {
        val devices = listOf(cam("a"), cam("b"), cam("c"))
        assertEquals(listOf("a", "b", "c"), CameraOrder.apply(devices, emptyList()).map { it.serial })
    }

    @Test
    fun `apply reorders according to saved serials and appends new devices`() {
        val devices = listOf(cam("a"), cam("b"), cam("c"), cam("d"))
        val ordered = CameraOrder.apply(devices, listOf("c", "a"))
        assertEquals(listOf("c", "a", "b", "d"), ordered.map { it.serial })
    }

    @Test
    fun `apply ignores stale serials and duplicates in saved order`() {
        val devices = listOf(cam("a"), cam("b"), cam("c"))
        val ordered = CameraOrder.apply(devices, listOf("ghost", "b", "b", "a", "old"))
        assertEquals(listOf("b", "a", "c"), ordered.map { it.serial })
    }

    @Test
    fun `move swaps positions cleanly`() {
        assertEquals(listOf("b", "a", "c"), CameraOrder.move(listOf("a", "b", "c"), 0, 1))
        assertEquals(listOf("b", "c", "a"), CameraOrder.move(listOf("a", "b", "c"), 0, 2))
        assertEquals(listOf("c", "a", "b"), CameraOrder.move(listOf("a", "b", "c"), 2, 0))
    }

    @Test
    fun `move ignores invalid or identical indices`() {
        val list = listOf("a", "b", "c")
        assertEquals(list, CameraOrder.move(list, 1, 1))
        assertEquals(list, CameraOrder.move(list, -1, 1))
        assertEquals(list, CameraOrder.move(list, 0, 5))
    }

    @Test
    fun `encode and decode round-trip deduplicating and trimming`() {
        val encoded = CameraOrder.encode(listOf(" a ", "", "b", "a", "c "))
        assertEquals(listOf("a", "b", "c"), CameraOrder.decode(encoded))
        assertEquals(emptyList<String>(), CameraOrder.decode(null))
        assertEquals(emptyList<String>(), CameraOrder.decode("   "))
    }
}

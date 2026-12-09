package com.makriq.iris.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemVerTest {
    @Test
    fun `compares semantic versions accurately`() {
        assertTrue(SemVer.isNewer("v1.0.1", "1.0.0"))
        assertTrue(SemVer.isNewer("1.1.0", "1.0.9"))
        assertTrue(SemVer.isNewer("2.0.0", "1.9.9"))
        assertFalse(SemVer.isNewer("v1.0.0", "1.0.0"))
        assertFalse(SemVer.isNewer("1.0.0", "1.0.1"))
        assertTrue(SemVer.isNewer("1.2.0-rc1", "1.1.9"))
    }
}

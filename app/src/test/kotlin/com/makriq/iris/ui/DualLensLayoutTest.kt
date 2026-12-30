package com.makriq.iris.ui

import com.makriq.iris.media.isDualLensVerticalAspect
import com.makriq.iris.ui.screens.LensViewMode
import com.makriq.iris.ui.screens.computeEffectiveVideoAspect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualLensLayoutTest {

    @Test
    fun detectsStackedVerticalDualLensFrames() {
        assertTrue(isDualLensVerticalAspect(2304f / 2592f))
        assertTrue(isDualLensVerticalAspect(8f / 9f))
        assertFalse(isDualLensVerticalAspect(16f / 9f))
        assertFalse(isDualLensVerticalAspect(1f))
        assertFalse(isDualLensVerticalAspect(null))
        assertFalse(isDualLensVerticalAspect(0f))
        assertFalse(isDualLensVerticalAspect(Float.NaN))
    }

    @Test
    fun computesTightAspectForBothAndSingleLensModes() {
        val stacked = 2304f / 2592f
        assertEquals(stacked, computeEffectiveVideoAspect(stacked, true, LensViewMode.BOTH), 0.001f)
        assertEquals(16f / 9f, computeEffectiveVideoAspect(stacked, true, LensViewMode.TOP), 0.001f)
        assertEquals(16f / 9f, computeEffectiveVideoAspect(stacked, true, LensViewMode.BOTTOM), 0.001f)
    }

    @Test
    fun fallsBackCleanlyWhenBaseAspectNotYetKnown() {
        assertEquals(8f / 9f, computeEffectiveVideoAspect(null, true, LensViewMode.BOTH), 0.001f)
        assertEquals(16f / 9f, computeEffectiveVideoAspect(null, true, LensViewMode.TOP), 0.001f)
        assertEquals(16f / 9f, computeEffectiveVideoAspect(null, false, LensViewMode.BOTH), 0.001f)
    }
}

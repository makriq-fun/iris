package com.makriq.iris.media

import com.makriq.iris.protocol.rps.RecordingEntry
import org.junit.Assert.*
import org.junit.Test

class ArchiveTimelineTest {
    private fun clip(start: Long, length: Int = 20) = ArchiveItem(
        entry = RecordingEntry("clip.mp4", "", "", length, 0, 0L),
        nodeRecordingId = start.toString(),
        startEpochMs = start,
    )

    @Test fun prerollAndSeekAcrossQualitySwitch() {
        val sd = clip(50_000, 50)
        val hd = clip(101_000)
        val after = clip(122_000)
        val clips = listOf(sd, hd, after)
        assertEquals(95_000L, clips.eventStart(100_000))
        assertEquals(sd, clips.atTime(95_000))
        assertTrue(hd.follows(sd))
        assertTrue(after.follows(hd))
        assertEquals(after, clips.atTime(116_000 + 10_000))
        assertEquals(hd, clips.atTime(126_000 - 10_000))
        assertNull(clips.atTime(121_000))
    }

    @Test fun missingVideoAndLongOutage() {
        val a = clip(10_000)
        val b = clip(90_000)
        val clips = listOf(a, b)
        assertFalse(b.follows(a))
        assertNull(clips.eventStart(60_000))
        assertNull(clips.atTime(30_000))
        assertEquals(90_000L, clips.eventStart(88_000))
    }

    @Test fun autoSpeedOnlyAcceleratesExplicitBackgroundVideo() {
        assertEquals(8f, clip(0).copy(triggerKind = "continuous_sd").reviewSpeed())
        assertEquals(1f, clip(0).copy(triggerKind = "human").reviewSpeed())
        assertEquals(1f, clip(0).copy(triggerKind = "continuous").reviewSpeed())
    }

    @Test fun midnightAndExactBoundary() {
        val before = clip(86_390_000, 10)
        val after = clip(86_400_000)
        val clips = listOf(before, after)
        assertEquals(after, clips.atTime(86_400_000))
        assertEquals(86_396_000L, clips.eventStart(86_401_000))
        assertTrue(after.follows(before))
        assertFalse(before.follows(after))
    }
}

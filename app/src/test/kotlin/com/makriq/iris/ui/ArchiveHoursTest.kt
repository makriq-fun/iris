package com.makriq.iris.ui

import com.makriq.iris.media.ArchiveItem
import com.makriq.iris.protocol.rps.RecordingEntry
import com.makriq.iris.ui.screens.recordingsByHour
import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveHoursTest {
    private fun clip(start: String, seconds: Int) =
        ArchiveItem(RecordingEntry("clip.mp4", start, "", seconds, 0, 0L))

    @Test
    fun splitsAtHourBoundaryAndPreservesPlaybackTarget() {
        val clip = clip("2026-12-21 09:59:30", 90)
        val hours = recordingsByHour(listOf(clip))
        assertEquals(setOf(9, 10), hours.keys)
        assertEquals(3570, hours.getValue(9).single().start)
        assertEquals(3600, hours.getValue(9).single().end)
        assertEquals(0, hours.getValue(10).single().start)
        assertEquals(60, hours.getValue(10).single().end)
        assertEquals(clip, hours.getValue(10).single().clip)
    }

    @Test
    fun excludesEmptyHoursAndClampsAtMidnight() {
        val hours = recordingsByHour(listOf(clip("09:55:00", 300), clip("23:59:00", 120), clip("?", 15)))
        assertEquals(setOf(9, 23), hours.keys)
        assertEquals(3600, hours.getValue(23).single().end)
    }
}

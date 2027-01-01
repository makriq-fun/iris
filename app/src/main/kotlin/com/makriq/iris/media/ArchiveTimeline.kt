package com.makriq.iris.media

import com.makriq.iris.protocol.alarm.AlarmEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val SWITCH_GAP_MS = 15_000L
internal val ArchiveItem.endMs get() = startEpochMs + entry.durationSeconds.coerceAtLeast(1) * 1000L
private val backgroundKinds = setOf(null, "", "continuous", "continuous_sd", "sd_sync")
internal val ArchiveItem.isTriggered get() = triggerKind?.lowercase() !in backgroundKinds

// Only accelerate explicitly identified background SD. A continuous HD file can contain events.
internal fun ArchiveItem.reviewSpeed() = if (triggerKind == "continuous_sd") 8f else 1f

internal fun ArchiveItem.follows(previous: ArchiveItem) =
    startEpochMs > previous.startEpochMs && startEpochMs - previous.endMs in -1000L..SWITCH_GAP_MS

internal fun List<ArchiveItem>.atTime(time: Long): ArchiveItem? =
    lastOrNull { time >= it.startEpochMs && time < it.endMs }

internal fun List<ArchiveItem>.eventStart(time: Long): Long? {
    val before = time - 5_000L
    val clip = atTime(time) ?: firstOrNull { it.startEpochMs in time..time + SWITCH_GAP_MS }
        ?: lastOrNull { it.endMs in (time - SWITCH_GAP_MS)..time } ?: return null
    val prior = atTime(before)
    return if (prior == clip || (prior != null && clip.follows(prior))) before
    else maxOf(before, clip.startEpochMs).coerceAtMost(clip.endMs - 1_000L)
}

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")
internal fun clockAt(time: Long): String =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(timeFormat)

data class ArchiveTimeline(
    val clips: List<ArchiveItem> = emptyList(),
    val events: List<AlarmEvent> = emptyList(),
    val origin: Long = 0L,
)

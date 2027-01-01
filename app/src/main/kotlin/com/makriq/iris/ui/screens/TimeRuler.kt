package com.makriq.iris.ui.screens

import android.app.TimePickerDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.makriq.iris.media.*
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

@Composable
internal fun TimeRuler(
    timeline: ArchiveTimeline,
    position: Long,
    onSeek: (Long) -> Unit,
    overview: Boolean = false,
    bounds: LongRange? = null,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val clips = timeline.clips
    val zone = ZoneId.systemDefault()
    fun constrain(value: Long) = if (bounds == null) value else value.coerceIn(bounds)
    val current by rememberUpdatedState(position)
    val commit by rememberUpdatedState(onSeek)
    var preview by remember { mutableStateOf<Long?>(null) }
    var span by rememberSaveable(bounds?.first) {
        val extent = (clips.lastOrNull()?.endMs ?: position) - (clips.firstOrNull()?.startEpochMs ?: position)
        mutableLongStateOf(when {
            !overview -> 120_000L
            extent <= 600_000L -> 600_000L
            extent <= 3_600_000L -> 3_600_000L
            else -> 86_400_000L
        })
    }
    val time = constrain(preview ?: position)
    // Scrub only after a short dwell, avoiding an HTTP range request for every pixel.
    LaunchedEffect(preview) {
        val target = preview ?: return@LaunchedEffect
        if (!overview && clips.atTime(target) != null) {
            kotlinx.coroutines.delay(180)
            commit(target)
        }
    }
    val date = Instant.ofEpochMilli(time).atZone(zone)
    val day = date.toLocalDate()
    val midnight = day.atStartOfDay(zone).toInstant().toEpochMilli()
    val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val fullDay = span == 86_400_000L
    val visible = if (fullDay) dayEnd - midnight else span
    val start = if (fullDay) midnight else time - span / 2
    val windowStart by rememberUpdatedState(start)
    val windowSize by rememberUpdatedState(visible)
    val origin = remember(clips, timeline.origin) {
        if (timeline.origin > 0) clips.eventStart(timeline.origin) else null
    }
    val markers = remember(timeline.events, clips, bounds) {
        timeline.events.filter { (bounds == null || it.epochMs in bounds) && clips.eventStart(it.epochMs) != null }
            .sortedBy { it.epochMs }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = {
            TimePickerDialog(context, { _, h, m ->
                commit(day.atTime(h, m).atZone(zone).toInstant().toEpochMilli())
            }, date.hour, date.minute, true).show()
        }) {
            Icon(Icons.Rounded.Schedule, "Перейти ко времени", Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(clockAt(time), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        }
        Spacer(Modifier.weight(1f))
        if (origin != null) {
            TextButton(onClick = { span = 120_000L; commit(origin) }) { Text("К событию") }
        } else {
            Text(formatArchiveDayChip(day), style = MaterialTheme.typography.labelLarge)
        }
    }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Canvas(
        Modifier.fillMaxWidth().height(64.dp)
            .semantics {
                contentDescription = "Время записи, ${clockAt(time)}"
                progressBarRangeInfo = ProgressBarRangeInfo((time - midnight).toFloat(), 0f..(dayEnd - midnight).toFloat())
                setProgress { commit(midnight + it.toLong()); true }
            }
            .pointerInput(markers, overview) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val initial = current
                    val base = windowStart
                    val length = windowSize
                    var dragged = false
                    var pinched = false
                    var cancelled = false
                    var x = down.position.x
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.isConsumed }) { cancelled = true; break }
                        val point = event.changes.first()
                        x = point.position.x.coerceIn(0f, size.width.toFloat())
                        if (event.changes.size > 1) {
                            pinched = true
                            span = (span / event.calculateZoom()).toLong().coerceIn(30_000L, 86_400_000L)
                        } else if (!pinched) {
                            val delta = point.position - down.position
                            if (!dragged && abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) {
                                cancelled = true
                                break
                            }
                            if (abs(delta.x) > viewConfiguration.touchSlop) dragged = true
                            if (dragged) preview = if (length >= 80_000_000L) {
                                base + (x / size.width * (length - 1)).toLong().coerceAtMost(length - 1)
                            } else initial - (delta.x / size.width * length).toLong()
                        }
                        if (dragged || pinched || !point.pressed) event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    val target = preview ?: (base + (x / size.width * length).toLong())
                    preview = null
                    if (!cancelled && !pinched) {
                        val mark = if (!dragged && down.position.y < 20.dp.toPx()) {
                            markers.minByOrNull { abs(it.epochMs - target) }
                                ?.takeIf { abs(it.epochMs - target) < length * 12.dp.toPx() / size.width }
                        } else null
                        commit(constrain(mark?.let { clips.eventStart(it.epochMs) } ?: target))
                        if (mark != null) span = 120_000L
                        else if (!dragged && length >= 80_000_000L) span = 3_600_000L
                    }
                }
            },
    ) {
        fun x(t: Long) = (t - start).toFloat() / visible * size.width
        val top = 17.dp.toPx()
        val height = 20.dp.toPx()
        drawRect(colors.surfaceContainerHighest, Offset(0f, top), Size(size.width, height))
        for (clip in clips) {
            val left = x(clip.startEpochMs).coerceAtLeast(0f)
            val right = x(clip.endMs).coerceAtMost(size.width)
            if (right <= left) continue
            drawRect(if (clip.isTriggered) colors.primary else colors.secondary.copy(alpha = .64f),
                Offset(left, top), Size((right - left).coerceAtLeast(2.dp.toPx()), height))
        }
        var previous = -100f
        for (mark in markers) {
            val p = x(mark.epochMs)
            if (p !in 0f..size.width || p - previous < 7.dp.toPx()) continue
            previous = p
            drawCircle(colors.tertiary, 4.dp.toPx(), Offset(p, 8.dp.toPx()))
            drawLine(colors.tertiary, Offset(p, 8.dp.toPx()), Offset(p, top), 2.dp.toPx())
        }
        val step = listOf(10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 14400, 21600)
            .first { it * 1000L >= visible / 5 }
        val interval = step * 1000L
        paint.textSize = 11.sp.toPx()
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.color = colors.onSurfaceVariant.toArgb()
        var tick = midnight + Math.floorDiv(start - midnight, interval) * interval
        while (tick <= start + visible) {
            val p = x(tick)
            val label = clockAt(tick).take(if (step < 60) 8 else 5)
            val half = paint.measureText(label) / 2
            drawLine(colors.outline, Offset(p, top + height), Offset(p, 43.dp.toPx()), 1.dp.toPx())
            if (p in half..size.width - half) {
                drawContext.canvas.nativeCanvas.drawText(label, p, 57.dp.toPx(), paint)
            }
            tick += interval
        }
        val cursor = x(time)
        drawLine(colors.surface, Offset(cursor, 10.dp.toPx()), Offset(cursor, 44.dp.toPx()), 5.dp.toPx())
        drawLine(colors.onSurface, Offset(cursor, 8.dp.toPx()), Offset(cursor, 46.dp.toPx()), 2.dp.toPx())
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(2 to "2 мин", 10 to "10 мин", 60 to "Час", 1440 to "Сутки").forEach { (minutes, title) ->
            val duration = minutes * 60_000L
            Surface(
                onClick = { span = duration },
                color = if (span == duration) colors.primaryContainer else colors.surfaceContainerHigh,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(Modifier.height(36.dp), contentAlignment = Alignment.Center) {
                    Text(title, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
    val nearest = remember(markers, time / 1000) {
        markers.sortedBy { abs(it.epochMs - time) }.take(3).sortedBy { it.epochMs }
    }
    if (nearest.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            nearest.forEach { event ->
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainerHighest,
                    onClick = { clips.eventStart(event.epochMs)?.let { span = 120_000L; commit(constrain(it)) } },
                ) {
                    Box(Modifier.height(64.dp)) {
                        if (event.imageUrl.isNotBlank()) EventImage(event, Modifier.fillMaxSize())
                        Surface(
                            color = androidx.compose.ui.graphics.Color.Black.copy(alpha = .7f),
                            contentColor = androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.align(Alignment.BottomStart),
                            shape = RoundedCornerShape(topEnd = 10.dp),
                        ) {
                            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(eventKindIcon(event.kind), eventKindTitle(event.kind), Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                                Text(clockAt(event.epochMs), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

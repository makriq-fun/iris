package com.makriq.iris.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.makriq.iris.media.ArchiveItem
import com.makriq.iris.media.ArchiveTimeline
import com.makriq.iris.media.atTime
import com.makriq.iris.media.clockAt
import com.makriq.iris.media.isTriggered
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.runtime.saveable.rememberSaveable
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.ui.ArchiveUiState
import com.makriq.iris.ui.components.ExpressiveStateView
import com.makriq.iris.ui.components.segmentedItemShape
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun ArchiveTabContent(
    devices: List<CameraDevice>,
    state: ArchiveUiState,
    days: List<LocalDate>,
    onSelectCamera: (String) -> Unit,
    onSelectDay: (LocalDate) -> Unit,
    onSetPinnedOnly: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onPlay: (serial: String, item: ArchiveItem, playlist: List<ArchiveItem>, offset: Long) -> Unit,
    onTogglePin: (ArchiveItem) -> Unit,
    onDownload: (ArchiveItem) -> Unit,
    bottomBarPadding: PaddingValues,
) {
    val activeSerial = state.selectedSerial ?: devices.firstOrNull()?.serial
    val dayChipListState = rememberLazyListState()

    LaunchedEffect(state.day, state.pinnedOnly, days) {
        if (!state.pinnedOnly) {
            val idx = days.indexOf(state.day)
            if (idx >= 0) {
                val offsetIndex = if (state.isNodeArchive) idx + 1 else idx
                dayChipListState.animateScrollToItem((offsetIndex - 1).coerceAtLeast(0))
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            if (devices.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    EventFilterMenu(
                        icon = Icons.Rounded.Videocam,
                        selected = activeSerial,
                        options = devices.map { it.serial to it.name },
                        highlighted = false,
                        onSelect = { serial -> if (serial != null) onSelectCamera(serial) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (devices.isEmpty()) {
                ExpressiveStateView(
                    icon = Icons.Rounded.VideocamOff,
                    title = "Камер пока нет",
                    detail = "Добавьте камеру в аккаунт, чтобы просматривать её архив записей.",
                    modifier = Modifier.fillMaxSize(),
                )
                return@Column
            }

            LazyRow(
                state = dayChipListState,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.isNodeArchive) {
                    item(key = "pinned_filter") {
                        FilterChip(
                            selected = state.pinnedOnly,
                            onClick = { onSetPinnedOnly(!state.pinnedOnly) },
                            label = { Text("Закреплённые") },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (state.pinnedOnly) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                }
                items(days, key = { it.toString() }) { date ->
                    val dayInfo = state.availableDays[date]
                    val hasRecordings = dayInfo != null && dayInfo.count > 0
                    FilterChip(
                        selected = !state.pinnedOnly && date == state.day,
                        onClick = { onSelectDay(date) },
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(formatArchiveDayChip(date))
                                if (hasRecordings) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                }
                            }
                        },
                    )
                }
            }

            var hour by remember(state.selectedSerial, state.day, state.pinnedOnly) {
                mutableStateOf<Int?>(null)
            }
            val byHour = remember(state.recordings) { recordingsByHour(state.recordings) }
            val selectedHour = hour?.takeIf { it in byHour }
            val filtered = selectedHour?.let { byHour.getValue(it).map(ClipSpan::clip) } ?: state.recordings

            val useTimeline = state.isNodeArchive && !state.pinnedOnly && !state.loading &&
                state.recordings.isNotEmpty() && state.recordings.all { it.startEpochMs > 0L }
            var showFiles by rememberSaveable { mutableStateOf(false) }
            if (useTimeline) {
                val clips = remember(state.recordings) { state.recordings.sortedBy { it.startEpochMs } }
                val timeline = remember(clips, state.events) { ArchiveTimeline(clips, state.events) }
                val zone = java.time.ZoneId.systemDefault()
                val bounds = state.day.atStartOfDay(zone).toInstant().toEpochMilli() until
                    state.day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                var time by rememberSaveable(activeSerial, state.day.toString()) {
                    mutableStateOf(clips.last().startEpochMs.coerceIn(bounds))
                }
                val current = clips.atTime(time)
                val following = clips.firstOrNull { it.startEpochMs > time }
                val target = current ?: following ?: clips.last()
                val seek = if (current != null) time else target.startEpochMs.coerceIn(bounds)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    TimeRuler(timeline, time, { time = it.coerceIn(bounds) }, overview = true, bounds = bounds)
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = {
                            activeSerial?.let { onPlay(it, target, clips, seek - target.startEpochMs) }
                        }) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                            Text(if (current != null) "Смотреть" else "С ${clockAt(seek)}")
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { showFiles = !showFiles }) {
                            Text(if (showFiles) "Только события" else "Все записи")
                        }
                    }
                    if (current == null) {
                        Text("В выбранное время записи нет", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (!useTimeline && !state.pinnedOnly && !state.loading && state.error == null && byHour.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                ArchiveHours(
                    hours = byHour,
                    selected = selectedHour,
                    scrollKey = "${state.selectedSerial}_${state.day}",
                    onSelect = { hour = it },
                )
            }

            val recordings = remember(filtered, useTimeline, showFiles) {
                if (useTimeline && !showFiles) filtered.filter { it.isTriggered } else filtered
            }
            Spacer(Modifier.height(8.dp))

            when {
                state.loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ContainedLoadingIndicator()
                    }
                }

                state.error != null && state.recordings.isEmpty() -> {
                    ExpressiveStateView(
                        icon = Icons.Rounded.CloudOff,
                        title = state.error.title,
                        detail = state.error.detail,
                        isError = true,
                        actionLabel = "Повторить",
                        onAction = onRefresh,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                state.recordings.isEmpty() -> {
                    ExpressiveStateView(
                        icon = when {
                            state.pinnedOnly -> Icons.Outlined.BookmarkBorder
                            state.isNodeArchive -> Icons.Rounded.Dns
                            else -> Icons.Rounded.SdStorage
                        },
                        title = if (state.pinnedOnly) "Нет закреплённых записей" else "Записей нет",
                        detail = when {
                            state.pinnedOnly -> "Нажмите на значок закладки у важного ролика, чтобы защитить его от автоудаления."
                            state.isNodeArchive -> "За выбранный день на сервере Iris Node записей не найдено."
                            else -> "За выбранный день на карте памяти камеры записей не найдено."
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                recordings.isEmpty() -> Text(
                    "Нет отдельных записей событий. Выберите время на шкале или откройте все записи.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 4.dp,
                            bottom = bottomBarPadding.calculateBottomPadding() + 24.dp,
                        ),
                    ) {
                        itemsIndexed(
                            items = recordings,
                            key = { idx, item ->
                                "${item.nodeRecordingId ?: item.entry.fileName}_${item.entry.startTime}_$idx"
                            },
                        ) { idx, item ->
                            RecordingRow(
                                item = item,
                                showDate = state.pinnedOnly,
                                downloading = item.nodeRecordingId != null &&
                                    state.downloadingId == item.nodeRecordingId,
                                pinning = item.nodeRecordingId != null &&
                                    state.pinningId == item.nodeRecordingId,
                                shape = segmentedItemShape(idx, recordings.size),
                                onClick = {
                                    val targetSerial = activeSerial ?: return@RecordingRow
                                    onPlay(targetSerial, item, state.recordings, 0L)
                                },
                                onTogglePin = { onTogglePin(item) },
                                onDownload = { onDownload(item) },
                            )
                            if (idx < recordings.lastIndex) {
                                Spacer(Modifier.height(3.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

internal data class ClipSpan(val start: Int, val end: Int, val clip: ArchiveItem)

internal fun recordingsByHour(items: List<ArchiveItem>): Map<Int, List<ClipSpan>> {
    val hours = mutableMapOf<Int, MutableList<ClipSpan>>()
    for (clip in items) {
        val clock = clip.entry.startTime.substringAfter(' ')
        val start = runCatching { LocalTime.parse(clock).toSecondOfDay() }.getOrNull() ?: continue
        val end = start + clip.entry.durationSeconds.coerceIn(1, 86400 - start)
        for (hour in start / 3600..(end - 1) / 3600) {
            val base = hour * 3600
            hours.getOrPut(hour) { mutableListOf() }.add(
                ClipSpan((start - base).coerceAtLeast(0), (end - base).coerceAtMost(3600), clip),
            )
        }
    }
    return hours
}

@Composable
private fun ArchiveHours(
    hours: Map<Int, List<ClipSpan>>,
    selected: Int?,
    scrollKey: Any,
    onSelect: (Int?) -> Unit,
) {
    val list = rememberLazyListState()
    LaunchedEffect(scrollKey) {
        list.scrollToItem(((selected ?: hours.keys.max()) - 2).coerceAtLeast(0))
    }
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { onSelect(null) },
            label = { Text("Сутки") },
        )
        Spacer(Modifier.width(10.dp))
        LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(24) { hour ->
                val spans = hours[hour].orEmpty()
                val isSelected = selected == hour
                Surface(
                    onClick = { onSelect(if (isSelected) null else hour) },
                    enabled = spans.isNotEmpty(),
                    shape = MaterialTheme.shapes.small,
                    color = if (isSelected) colors.primaryContainer else colors.surfaceContainerHigh,
                    contentColor = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
                ) {
                    Column(Modifier.width(76.dp).padding(8.dp)) {
                        Text(
                            "%02d:00".format(hour),
                            style = MaterialTheme.typography.labelMedium,
                            color = when {
                                spans.isEmpty() -> colors.outline
                                isSelected -> colors.onPrimaryContainer
                                else -> colors.onSurface
                            },
                        )
                        Spacer(Modifier.height(6.dp))
                        Canvas(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
                            drawRect(colors.outlineVariant)
                            for (span in spans) {
                                val color = when (span.clip.triggerKind?.lowercase()) {
                                    "human", "face" -> colors.tertiary
                                    "vehicle" -> colors.secondary
                                    else -> colors.primary
                                }
                                drawRect(
                                    color,
                                    Offset(size.width * span.start / 3600f, 0f),
                                    Size((size.width * (span.end - span.start) / 3600f).coerceAtLeast(2f), size.height),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordingRow(
    item: ArchiveItem,
    showDate: Boolean,
    downloading: Boolean,
    pinning: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onDownload: () -> Unit,
) {
    val entry = item.entry
    Surface(
        onClick = onClick,
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(42.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Воспроизвести",
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (showDate) {
                        "${entry.startTime.substringBefore(' ')} · ${formatTimeRange(entry.startTime, entry.endTime)}"
                    } else {
                        formatTimeRange(entry.startTime, entry.endTime)
                    },
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val icon = when (item.triggerKind?.lowercase()) {
                        "human", "face" -> Icons.Rounded.Person
                        "vehicle" -> Icons.Rounded.DirectionsCar
                        "motion", "pet", "line_cross", "area_intrusion", "doorbell" -> Icons.Rounded.Sensors
                        else -> if (entry.isMotion) Icons.Rounded.Sensors else Icons.Rounded.Videocam
                    }
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = describeRecording(item),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (item.isNodeRecording) {
                IconButton(
                    shapes = IconButtonDefaults.shapes(),
                    onClick = onTogglePin,
                    enabled = !pinning,
                ) {
                    if (pinning) {
                        LoadingIndicator(modifier = Modifier.size(20.dp))
                    } else {
                        Icon(
                            imageVector = if (item.pinned) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = if (item.pinned) "Открепить" else "Закрепить",
                            tint = if (item.pinned) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                IconButton(
                    shapes = IconButtonDefaults.shapes(),
                    onClick = onDownload,
                    enabled = !downloading,
                ) {
                    if (downloading) {
                        LoadingIndicator(modifier = Modifier.size(20.dp))
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = "Сохранить видео",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

internal fun formatArchiveDayChip(date: LocalDate): String {
    val today = LocalDate.now()
    if (date == today) return "Сегодня"
    if (date == today.minusDays(1)) return "Вчера"
    return DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("ru")).format(date)
}

private fun formatTimeRange(startTime: String, endTime: String): String {
    val start = startTime.substringAfter(' ', startTime)
    val end = endTime.substringAfter(' ', endTime)
    return if (end.isNotBlank() && end != start) "$start — $end" else start
}

private fun describeRecording(item: ArchiveItem): String {
    val entry = item.entry
    val kind = when (item.triggerKind?.lowercase()) {
        "human" -> "Человек"
        "vehicle" -> "Транспорт"
        "motion" -> "Движение"
        "pet" -> "Животное"
        "doorbell" -> "Звонок"
        "face" -> "Лицо"
        "sd_sync" -> "Архив SD"
        "continuous_sd" -> "Непрерывная (SD)"
        "continuous" -> "Непрерывная"
        else -> when {
            entry.isMotion -> "Движение"
            entry.isContinuous -> "Непрерывная"
            else -> "Запись"
        }
    }
    val mins = entry.durationSeconds / 60
    val secs = entry.durationSeconds % 60
    val duration = when {
        mins > 0 && secs > 0 -> "$mins мин $secs с"
        mins > 0 -> "$mins мин"
        else -> "$secs с"
    }
    val sizePart = if (item.sizeBytes > 0L) " · ${formatSize(item.sizeBytes)}" else ""
    return "$kind · $duration$sizePart"
}

private fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) String.format(Locale.US, "%.1f МБ", mb) else "${bytes / 1024} КБ"
}

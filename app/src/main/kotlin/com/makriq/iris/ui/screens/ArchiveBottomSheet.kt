package com.makriq.iris.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import com.makriq.iris.ui.ArchiveUiState
import com.makriq.iris.ui.components.ExpressiveStateView
import com.makriq.iris.ui.components.segmentedItemShape
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun ArchiveBottomSheet(
    state: ArchiveUiState,
    onSelectDay: (LocalDate) -> Unit,
    onSetPinnedOnly: (Boolean) -> Unit,
    onPlay: (ArchiveItem) -> Unit,
    onTogglePin: (ArchiveItem) -> Unit,
    onDownload: (ArchiveItem) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val days = remember(state.availableDays) {
        val recent = (0L until 14L).map { LocalDate.now().minusDays(it) }
        (recent + state.availableDays.keys).distinct().sortedDescending()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (state.isNodeArchive) "Архив сервера" else "Архив SD-карты",
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (state.isNodeArchive) {
                            if (state.pinnedOnly) {
                                "Закреплённые записи не удаляются автоматически"
                            } else {
                                "Записи на сервере Iris Node"
                            }
                        } else {
                            "Записи, сохранённые на камере"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(shapes = IconButtonDefaults.shapes(), onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Закрыть",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Days & Pinned filter row
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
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
                                Text(formatDayChip(date))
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

            var hour by remember(state.day, state.pinnedOnly) { mutableStateOf<Int?>(null) }
            val byHour = remember(state.recordings) { recordingsByHour(state.recordings) }
            val selected = hour?.takeIf { it in byHour }
            val recordings = selected?.let { byHour.getValue(it).map(ClipSpan::clip) } ?: state.recordings
            if (!state.pinnedOnly && !state.loading && state.error == null && byHour.isNotEmpty()) {
                ArchiveHours(byHour, selected, state.day) { hour = it }
            }
            Spacer(Modifier.height(12.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 260.dp, max = 460.dp),
            ) {
                when {
                    state.loading -> {
                        Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                            ContainedLoadingIndicator()
                        }
                    }

                    state.error != null -> {
                        ExpressiveStateView(
                            icon = Icons.Rounded.CloudOff,
                            title = state.error.title,
                            detail = state.error.detail,
                            isError = true,
                            actionLabel = "Повторить",
                            onAction = onRetry,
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
                        )
                    }

                    else -> {
                        LazyColumn(
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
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
                                    onClick = { onPlay(item) },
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
    androidx.compose.runtime.LaunchedEffect(scrollKey) {
        list.scrollToItem(((selected ?: hours.keys.max()) - 2).coerceAtLeast(0))
    }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text("Сутки") })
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

private fun formatDayChip(date: LocalDate): String {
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

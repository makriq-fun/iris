package com.makriq.iris.ui.screens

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.makriq.iris.protocol.rps.RecordingEntry
import com.makriq.iris.ui.ArchiveUiState
import com.makriq.iris.ui.components.ExpressiveStateView
import com.makriq.iris.ui.components.segmentedItemShape
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun ArchiveBottomSheet(
    state: ArchiveUiState,
    onSelectDay: (LocalDate) -> Unit,
    onPlay: (RecordingEntry) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val days = remember { (0L until 14L).map { LocalDate.now().minusDays(it) } }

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
                        text = "Архив SD-карты",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Записи, сохранённые на камере",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Закрыть",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(days, key = { it.toString() }) { date ->
                    FilterChip(
                        selected = date == state.day,
                        onClick = { onSelectDay(date) },
                        label = { Text(formatDayChip(date)) },
                    )
                }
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
                            icon = Icons.Rounded.SdStorage,
                            title = "Записей нет",
                            detail = "За выбранный день на карте памяти камеры записей не найдено.",
                        )
                    }

                    else -> {
                        LazyColumn(
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                        ) {
                            itemsIndexed(
                                items = state.recordings,
                                key = { idx, item -> "${item.fileName}_${item.startTime}_$idx" },
                            ) { idx, item ->
                                RecordingRow(
                                    entry = item,
                                    shape = segmentedItemShape(idx, state.recordings.size),
                                    onClick = { onPlay(item) },
                                )
                                if (idx < state.recordings.lastIndex) {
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

@Composable
private fun RecordingRow(
    entry: RecordingEntry,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Воспроизвести",
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = formatTimeRange(entry),
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = if (entry.isMotion) Icons.Rounded.Sensors else Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = describeRecording(entry),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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

private fun formatTimeRange(entry: RecordingEntry): String {
    val start = entry.startTime.substringAfter(' ', entry.startTime)
    val end = entry.endTime.substringAfter(' ', entry.endTime)
    return if (end.isNotBlank() && end != start) "$start — $end" else start
}

private fun describeRecording(entry: RecordingEntry): String {
    val kind = when {
        entry.isMotion -> "Движение"
        entry.isContinuous -> "Непрерывная"
        else -> "Запись"
    }
    val mins = entry.durationSeconds / 60
    val secs = entry.durationSeconds % 60
    val duration = when {
        mins > 0 && secs > 0 -> "$mins мин $secs с"
        mins > 0 -> "$mins мин"
        else -> "$secs с"
    }
    return "$kind · $duration"
}

package com.makriq.iris.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.toBitmap
import com.makriq.iris.media.ArchiveItem
import com.makriq.iris.protocol.alarm.AlarmEvent
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.ui.ArchiveUiState
import com.makriq.iris.ui.EventsUiState
import com.makriq.iris.ui.components.ExpressiveStateView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

enum class HistorySection {
    EVENTS,
    ARCHIVE,
}

@Composable
fun EventsScreen(
    devices: List<CameraDevice>,
    state: EventsUiState,
    section: HistorySection = HistorySection.EVENTS,
    onSelectSection: (HistorySection) -> Unit = {},
    archiveState: ArchiveUiState = ArchiveUiState(),
    onSelectCamera: (String?) -> Unit,
    onSelectFilter: (EventKind?) -> Unit,
    onRefresh: () -> Unit,
    onSaveBitmap: suspend (Bitmap) -> Boolean,
    onOpenEventVideo: (serial: String, recordingId: String?, seekMs: Long, eventTime: Long) -> Unit = { _, _, _, _ -> },
    onSelectArchiveCamera: (String) -> Unit = {},
    onSelectArchiveDay: (LocalDate) -> Unit = {},
    onSetArchivePinnedOnly: (Boolean) -> Unit = {},
    onRefreshArchive: () -> Unit = {},
    onToggleArchivePin: suspend (ArchiveItem) -> Boolean = { false },
    onSaveArchiveRecording: suspend (ArchiveItem) -> Boolean = { false },
    onOpenArchiveRecording: (serial: String, item: ArchiveItem, playlist: List<ArchiveItem>, offset: Long) -> Unit = { _, _, _, _ -> },
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var openedEvent by remember { mutableStateOf<AlarmEvent?>(null) }

    var chooseDate by remember { mutableStateOf(false) }
    var dayFilter by remember(state.selectedSerial) { mutableStateOf<LocalDate?>(null) }
    val days = remember(state.events) {
        state.events.mapNotNull { parseEventDay(it.timeText) }.distinct().sortedDescending()
    }
    val selectedDay = dayFilter?.takeIf { it in days }
    val visible = remember(state.events, state.selectedFilter, selectedDay) {
        state.visibleEvents.filter { selectedDay == null || parseEventDay(it.timeText) == selectedDay }
    }
    val archiveDays = remember(archiveState.availableDays) {
        val recent = (0L until 14L).map { LocalDate.now().minusDays(it) }
        (recent + archiveState.availableDays.keys).distinct().sortedDescending()
    }
    val filterOptions = remember {
        listOf(
            null to "Все типы",
            EventKind.HUMAN to "Люди",
            EventKind.MOTION to "Движение",
            EventKind.VEHICLE to "Авто",
            EventKind.PET to "Животные",
            EventKind.DOORBELL to "Звонок",
        )
    }

    val isRefreshing = when (section) {
        HistorySection.EVENTS -> state.refreshing
        HistorySection.ARCHIVE -> archiveState.refreshing
    }
    val hasDateChoices = when (section) {
        HistorySection.EVENTS -> days.isNotEmpty()
        HistorySection.ARCHIVE -> devices.isNotEmpty() && archiveDays.isNotEmpty()
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("История", style = MaterialTheme.typography.headlineSmallEmphasized)
                        val subtitle = when (section) {
                            HistorySection.EVENTS -> selectedDay?.let { formatDayHeader(it) }
                            HistorySection.ARCHIVE -> when {
                                archiveState.isNodeArchive && archiveState.pinnedOnly ->
                                    "Закреплённые · сервер"
                                archiveState.isNodeArchive -> "Архив сервера"
                                else -> "Архив SD-карты"
                            }
                        }
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    Box {
                        IconButton(
                            shapes = IconButtonDefaults.shapes(),
                            onClick = { chooseDate = true },
                            enabled = hasDateChoices,
                        ) {
                            Icon(Icons.Rounded.DateRange, "Выбрать дату")
                        }
                        DropdownMenu(expanded = chooseDate, onDismissRequest = { chooseDate = false }) {
                            if (section == HistorySection.EVENTS) {
                                DropdownMenuItem(
                                    text = { Text("Все даты") },
                                    trailingIcon = {
                                        if (selectedDay == null) {
                                            Icon(Icons.Rounded.Check, "Выбрано", tint = MaterialTheme.colorScheme.primary)
                                        }
                                    },
                                    onClick = {
                                        dayFilter = null
                                        chooseDate = false
                                    },
                                )
                                days.forEach { day ->
                                    DropdownMenuItem(
                                        text = { Text(formatDayHeader(day)) },
                                        trailingIcon = {
                                            if (selectedDay == day) {
                                                Icon(Icons.Rounded.Check, "Выбрано", tint = MaterialTheme.colorScheme.primary)
                                            }
                                        },
                                        onClick = {
                                            dayFilter = day
                                            chooseDate = false
                                        },
                                    )
                                }
                            } else {
                                archiveDays.forEach { day ->
                                    val count = archiveState.availableDays[day]?.count ?: 0
                                    val label = if (count > 0) {
                                        "${formatDayHeader(day)} · $count"
                                    } else {
                                        formatDayHeader(day)
                                    }
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        trailingIcon = {
                                            if (!archiveState.pinnedOnly && archiveState.day == day) {
                                                Icon(Icons.Rounded.Check, "Выбрано", tint = MaterialTheme.colorScheme.primary)
                                            }
                                        },
                                        onClick = {
                                            onSelectArchiveDay(day)
                                            chooseDate = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                    IconButton(
                        shapes = IconButtonDefaults.shapes(),
                        onClick = {
                            when (section) {
                                HistorySection.EVENTS -> onRefresh()
                                HistorySection.ARCHIVE -> onRefreshArchive()
                            }
                        },
                        enabled = !isRefreshing,
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Обновить")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier.padding(bottom = bottomBarPadding.calculateBottomPadding()),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            HistorySectionSwitcher(
                selected = section,
                onSelect = onSelectSection,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )

            val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            AnimatedContent(
                targetState = section,
                transitionSpec = { fadeIn(effectsSpec) togetherWith fadeOut(effectsSpec) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                label = "historySection",
            ) { activeSection ->
                when (activeSection) {
                    HistorySection.EVENTS -> {
                        PullToRefreshBox(
                            isRefreshing = state.refreshing,
                            onRefresh = onRefresh,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            Column(Modifier.fillMaxSize()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (devices.size > 1) {
                                        EventFilterMenu(
                                            icon = Icons.Rounded.Videocam,
                                            selected = state.selectedSerial,
                                            options = listOf(null to "Все камеры") + devices.map { it.serial to it.name },
                                            onSelect = onSelectCamera,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    EventFilterMenu(
                                        icon = state.selectedFilter?.let { eventKindIcon(it) } ?: Icons.Rounded.Tune,
                                        selected = state.selectedFilter,
                                        options = filterOptions,
                                        onSelect = onSelectFilter,
                                        modifier = Modifier.weight(1f),
                                    )
                                }

                                when {
                                    state.loading -> {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            ContainedLoadingIndicator()
                                        }
                                    }

                                    state.error != null && state.events.isEmpty() -> {
                                        ExpressiveStateView(
                                            icon = Icons.Rounded.CloudOff,
                                            title = state.error.title,
                                            detail = state.error.detail,
                                            isError = true,
                                            actionLabel = "Повторить",
                                            onAction = onRefresh,
                                        )
                                    }

                                    visible.isEmpty() -> {
                                        ExpressiveStateView(
                                            icon = Icons.Rounded.NotificationsNone,
                                            title = if (state.selectedFilter == null) "Пока тихо" else "Ничего не найдено",
                                            detail = if (state.selectedFilter == null) {
                                                "Нет недавних событий."
                                            } else {
                                                "Событий выбранного типа нет. Попробуйте сбросить фильтр."
                                            },
                                            actionLabel = if (state.selectedFilter != null) "Показать все" else null,
                                            onAction = if (state.selectedFilter != null) {
                                                { onSelectFilter(null) }
                                            } else {
                                                null
                                            },
                                        )
                                    }

                                    else -> {
                                        if (state.failedCameras > 0) {
                                            Text(
                                                "Не удалось обновить камеры · ${state.failedCameras}",
                                                color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                            )
                                        }
                                        val grouped = remember(visible) {
                                            visible.groupBy { parseEventDay(it.timeText) }
                                        }
                                        LazyColumn(
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(
                                                start = 16.dp,
                                                end = 16.dp,
                                                top = 4.dp,
                                                bottom = bottomBarPadding.calculateBottomPadding() + 24.dp,
                                            ),
                                        ) {
                                            grouped.forEach { (day, dayEvents) ->
                                                item(key = "header_${day ?: "other"}") {
                                                    Text(
                                                        text = formatDayHeader(day),
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.padding(start = 6.dp, top = 14.dp, bottom = 8.dp),
                                                    )
                                                }
                                                itemsIndexed(
                                                    items = dayEvents,
                                                    key = { index, event -> "${event.serial}_${event.id}_${event.timeText}_$index" },
                                                ) { idx, event ->
                                                    EventRow(
                                                        event = event,
                                                        subtitle = if (state.selectedSerial == null) {
                                                            devices.find { it.serial == event.serial }?.name
                                                        } else null,
                                                        timeline = true,
                                                        shape = MaterialTheme.shapes.large,
                                                        onClick = { openedEvent = event },
                                                        onOpenVideo = event.takeIf { it.recordingId != null || it.epochMs > 0 }?.let { source ->
                                                            val targetSerial = event.serial.ifBlank { state.selectedSerial.orEmpty() }
                                                            if (targetSerial.isNotBlank()) {
                                                                { onOpenEventVideo(targetSerial, source.recordingId, event.recordingOffsetSeconds * 1_000L, event.epochMs) }
                                                            } else {
                                                                null
                                                            }
                                                        },
                                                    )
                                                    if (idx < dayEvents.lastIndex) {
                                                        Spacer(Modifier.height(14.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HistorySection.ARCHIVE -> {
                        ArchiveTabContent(
                            devices = devices,
                            state = archiveState,
                            days = archiveDays,
                            onSelectCamera = onSelectArchiveCamera,
                            onSelectDay = onSelectArchiveDay,
                            onSetPinnedOnly = onSetArchivePinnedOnly,
                            onRefresh = onRefreshArchive,
                            onPlay = onOpenArchiveRecording,
                            onTogglePin = { item ->
                                scope.launch {
                                    val ok = onToggleArchivePin(item)
                                    if (ok) {
                                        snackbar.showSnackbar(
                                            if (!item.pinned) "Запись закреплена" else "Запись откреплена",
                                        )
                                    }
                                }
                            },
                            onDownload = { item ->
                                scope.launch {
                                    val ok = onSaveArchiveRecording(item)
                                    snackbar.showSnackbar(
                                        if (ok) "Видео сохранено в Movies/Iris" else "Не удалось сохранить видео",
                                    )
                                }
                            },
                            bottomBarPadding = bottomBarPadding,
                        )
                    }
                }
            }
        }
    }

    openedEvent?.let { event ->
        val videoAction = event.takeIf { it.recordingId != null || it.epochMs > 0 }?.let { source ->
            val targetSerial = event.serial.ifBlank { state.selectedSerial.orEmpty() }
            if (targetSerial.isNotBlank()) {
                {
                    openedEvent = null
                    onOpenEventVideo(targetSerial, source.recordingId, event.recordingOffsetSeconds * 1_000L, event.epochMs)
                }
            } else {
                null
            }
        }
        EventPhotoDialog(
            event = event,
            onDismiss = { openedEvent = null },
            onOpenVideo = videoAction,
            onSave = { bitmap ->
                scope.launch {
                    val saved = onSaveBitmap(bitmap)
                    snackbar.showSnackbar(
                        if (saved) "Фото сохранено в галерею" else "Не удалось сохранить фото",
                    )
                }
            },
        )
    }
}

@Composable
private fun HistorySectionSwitcher(
    selected: HistorySection,
    onSelect: (HistorySection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        FilledTonalToggleButton(
            checked = selected == HistorySection.EVENTS,
            onCheckedChange = { checked ->
                if (checked && selected != HistorySection.EVENTS) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelect(HistorySection.EVENTS)
                }
            },
            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Icon(Icons.Rounded.Notifications, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("События", style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
        FilledTonalToggleButton(
            checked = selected == HistorySection.ARCHIVE,
            onCheckedChange = { checked ->
                if (checked && selected != HistorySection.ARCHIVE) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelect(HistorySection.ARCHIVE)
                }
            },
            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Архив", style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
internal fun <T> EventFilterMenu(
    icon: ImageVector,
    selected: T?,
    options: List<Pair<T?, String>>,
    onSelect: (T?) -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = selected != null,
) {
    var expanded by remember { mutableStateOf(false) }
    val label = options.firstOrNull { it.first == selected }?.second ?: options.firstOrNull()?.second.orEmpty()
    val colors = MaterialTheme.colorScheme
    Box(modifier) {
        FilledTonalButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth(),
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = if (!highlighted) colors.surfaceContainerHigh else colors.primaryContainer,
                contentColor = if (!highlighted) colors.onSurface else colors.onPrimaryContainer,
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Icon(icon, null, Modifier.size(20.dp), tint = if (!highlighted) colors.primary else colors.onPrimaryContainer)
            Spacer(Modifier.width(8.dp))
            Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(20.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (value, title) ->
                DropdownMenuItem(
                    text = { Text(title) },
                    trailingIcon = {
                        if (selected == value) Icon(Icons.Rounded.Check, "Выбрано", tint = colors.primary)
                    },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                )
            }
        }
    }
}

@Composable
internal fun EventImage(event: AlarmEvent, modifier: Modifier) {
    AsyncImage(
        model = ImageRequest.Builder(LocalContext.current)
            .data(event.imageUrl)
            .memoryCacheKey(event.stableImageKey)
            .diskCacheKey(event.stableImageKey)
            .crossfade(true)
            .build(),
        contentDescription = eventKindTitle(event.kind),
        contentScale = ContentScale.Crop,
        modifier = modifier,
    )
}

@Composable
internal fun EventRow(
    event: AlarmEvent,
    shape: androidx.compose.ui.graphics.Shape,
    subtitle: String? = null,
    timeline: Boolean = false,
    onClick: () -> Unit,
    onOpenVideo: (() -> Unit)? = null,
) {
    if (timeline) {
        Row(Modifier.fillMaxWidth()) {
            val scheme = MaterialTheme.colorScheme
            val (accent, ink) = when (event.kind) {
                EventKind.HUMAN, EventKind.FACE -> scheme.primary to scheme.onPrimary
                EventKind.VEHICLE -> scheme.tertiaryContainer to scheme.onTertiaryContainer
                else -> scheme.secondaryContainer to scheme.onSecondaryContainer
            }
            Column(Modifier.width(58.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(44.dp)
                        .clip(if (event.kind == EventKind.HUMAN) MaterialShapes.Cookie7Sided.toShape() else CircleShape)
                        .background(accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(eventKindIcon(event.kind), null, tint = ink)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    extractClock(event.timeText).take(5),
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                )
                Spacer(Modifier.height(10.dp))
                Box(Modifier.width(2.dp).height(64.dp).background(scheme.outlineVariant, CircleShape))
            }
            Spacer(Modifier.width(10.dp))
            Surface(
                onClick = onClick,
                shape = shape,
                color = scheme.surfaceContainerHigh,
                modifier = Modifier.weight(1f),
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(1.78f)) {
                    if (event.imageUrl.isNotBlank()) {
                        EventImage(event, Modifier.fillMaxSize())
                    } else {
                        Icon(eventKindIcon(event.kind), null, Modifier.align(Alignment.Center).size(48.dp))
                    }
                    Box(Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0.25f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f)),
                    ))
                    Row(
                        Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(eventKindTitle(event.kind), color = Color.White, style = MaterialTheme.typography.titleMediumEmphasized)
                            if (subtitle != null) {
                                Text(subtitle, color = Color.White, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (onOpenVideo != null) {
                            FilledIconButton(onClick = onOpenVideo, shapes = IconButtonDefaults.shapes()) {
                                Icon(Icons.Rounded.PlayArrow, "Смотреть видео")
                            }
                        }
                    }
                }
            }
        }
        return
    }
    Surface(
        onClick = onClick,
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 108.dp, height = 76.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = eventKindIcon(event.kind),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(24.dp),
                )
                if (event.imageUrl.isNotBlank()) {
                    EventImage(event, Modifier.fillMaxSize())
                }
            }

            Spacer(Modifier.width(14.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    text = eventKindTitle(event.kind),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = eventKindIcon(event.kind),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = extractClock(event.timeText),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (onOpenVideo != null) {
                FilledTonalIconButton(
                    shapes = IconButtonDefaults.shapes(),
                    onClick = onOpenVideo,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Смотреть видео",
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Genuine full-screen Dialog with pinch-to-zoom and Save-to-Gallery action. */
@Composable
internal fun EventPhotoDialog(
    event: AlarmEvent,
    onDismiss: () -> Unit,
    onOpenVideo: (() -> Unit)? = null,
    onSave: (Bitmap) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            if (event.imageUrl.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(event.imageUrl)
                        .memoryCacheKey(event.stableImageKey)
                        .diskCacheKey(event.stableImageKey)
                        .crossfade(true)
                        .build(),
                    contentDescription = eventKindTitle(event.kind),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.1f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                },
                            )
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                scale = nextScale
                                offset = if (nextScale > 1.02f) offset + pan else Offset.Zero
                            }
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
            }

            // Top bar overlay
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onDismiss,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.55f),
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Закрыть")
                }

                Spacer(Modifier.width(12.dp))

                Column(Modifier.weight(1f)) {
                    Text(
                        text = eventKindTitle(event.kind),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = Color.White,
                    )
                    Text(
                        text = event.timeText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = Color.White.copy(alpha = 0.78f),
                    )
                }

                if (event.imageUrl.isNotBlank()) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                val loader = SingletonImageLoader.get(context)
                                val req = ImageRequest.Builder(context)
                                    .data(event.imageUrl)
                                    .memoryCacheKey(event.stableImageKey)
                                    .diskCacheKey(event.stableImageKey)
                                    .allowHardware(false)
                                    .build()
                                val result = loader.execute(req)
                                if (result is SuccessResult) {
                                    onSave(result.image.toBitmap())
                                }
                            }
                        },
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = Color.Black.copy(alpha = 0.55f),
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = "Сохранить в галерею")
                    }
                }
            }

            if (onOpenVideo != null) {
                Button(
                    onClick = onOpenVideo,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 24.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Смотреть на видео")
                }
            }
        }
    }
}

internal fun eventKindTitle(kind: EventKind): String = when (kind) {
    EventKind.HUMAN -> "Человек"
    EventKind.MOTION -> "Движение"
    EventKind.VEHICLE -> "Автомобиль"
    EventKind.DOORBELL -> "Звонок"
    EventKind.PET -> "Животное"
    EventKind.LINE_CROSS -> "Пересечение линии"
    EventKind.AREA_INTRUSION -> "Проникновение"
    EventKind.FACE -> "Лицо"
    EventKind.OTHER -> "Событие"
}

internal fun eventKindIcon(kind: EventKind): ImageVector = when (kind) {
    EventKind.HUMAN -> Icons.Rounded.Person
    EventKind.FACE -> Icons.Rounded.Face
    EventKind.VEHICLE -> Icons.Rounded.DirectionsCar
    EventKind.PET -> Icons.Rounded.Pets
    EventKind.DOORBELL -> Icons.Rounded.NotificationsActive
    EventKind.MOTION, EventKind.LINE_CROSS, EventKind.AREA_INTRUSION -> Icons.Rounded.Sensors
    EventKind.OTHER -> Icons.Rounded.NotificationsNone
}

private fun parseEventDay(timeText: String): LocalDate? =
    runCatching { LocalDate.parse(timeText.substringBefore(' ')) }.getOrNull()

private fun extractClock(timeText: String): String =
    timeText.substringAfter(' ', "").take(8).ifBlank { timeText }

private fun formatDayHeader(day: LocalDate?): String {
    if (day == null) return "Ранее"
    val today = LocalDate.now()
    val fmt = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru"))
    return when (day) {
        today -> "Сегодня"
        today.minusDays(1) -> "Вчера"
        else -> fmt.format(day)
    }
}

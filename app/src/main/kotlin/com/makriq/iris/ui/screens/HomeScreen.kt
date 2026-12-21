package com.makriq.iris.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.makriq.iris.data.CameraOrder
import com.makriq.iris.data.CameraReachability
import com.makriq.iris.data.SnapshotStore
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.ui.components.CameraStatusBadge
import com.makriq.iris.ui.components.ExpressiveStateView
import com.makriq.iris.ui.components.IrisEmblem
import com.makriq.iris.ui.theme.LocalIrisSemantics
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.isActive

private enum class CameraLayout { OVERVIEW, GRID, LIST }

@Composable
fun HomeScreen(
    login: String,
    devices: List<CameraDevice>,
    statuses: Map<String, CameraReachability>,
    recording: Set<String>,
    thumbVersions: Map<String, Long>,
    snapshots: SnapshotStore,
    refreshing: Boolean,
    onDraggingChange: (Boolean) -> Unit = {},
    onReorderCameras: (List<String>) -> Unit,
    onOpenCamera: (CameraDevice) -> Unit,
    onEvents: (CameraDevice) -> Unit,
    onArchive: (CameraDevice) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var layout by rememberSaveable { mutableStateOf(CameraLayout.OVERVIEW) }
    val online = devices.count { statuses[it.serial] == CameraReachability.ONLINE }
    val offline = devices.count { statuses[it.serial] == CameraReachability.OFFLINE }
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val edgeThresholdPx = with(density) { 96.dp.toPx() }
    val maxAutoScrollPxPerSec = with(density) { 640.dp.toPx() }

    val currentDevices by rememberUpdatedState(devices)
    val currentOnReorder by rememberUpdatedState(onReorderCameras)
    val currentOnDraggingChange by rememberUpdatedState(onDraggingChange)

    var draggedSerial by remember { mutableStateOf<String?>(null) }
    var draggedOffset by remember { mutableFloatStateOf(0f) }
    var pointerY by remember { mutableFloatStateOf(0f) }

    DisposableEffect(Unit) {
        onDispose { currentOnDraggingChange(false) }
    }

    fun checkAndApplySwap(serial: String) {
        val list = currentDevices
        val currentIndex = list.indexOfFirst { it.serial == serial }
        if (currentIndex < 0) return

        val visible = listState.layoutInfo.visibleItemsInfo
        val draggedInfo = visible.firstOrNull { it.key == serial } ?: return
        val visualCenter = draggedInfo.offset + draggedInfo.size / 2f + draggedOffset

        if (draggedOffset > 0f && currentIndex < list.lastIndex) {
            val nextInfo = visible.firstOrNull { it.index == currentIndex + 1 }
            if (nextInfo != null && visualCenter > nextInfo.offset) {
                val spacing = nextInfo.offset - (draggedInfo.offset + draggedInfo.size)
                val firstIndex = listState.firstVisibleItemIndex
                val firstOffset = listState.firstVisibleItemScrollOffset
                currentOnReorder(CameraOrder.move(list.map { it.serial }, currentIndex, currentIndex + 1))
                listState.requestScrollToItem(firstIndex, firstOffset)
                draggedOffset -= (nextInfo.size + spacing)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        } else if (draggedOffset < 0f && currentIndex > 0) {
            val prevInfo = visible.firstOrNull { it.index == currentIndex - 1 }
            if (prevInfo != null && visualCenter < prevInfo.offset + prevInfo.size) {
                val firstIndex = listState.firstVisibleItemIndex
                val firstOffset = listState.firstVisibleItemScrollOffset
                currentOnReorder(CameraOrder.move(list.map { it.serial }, currentIndex, currentIndex - 1))
                listState.requestScrollToItem(firstIndex, firstOffset)
                draggedOffset += (draggedInfo.offset - prevInfo.offset)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    // Continuous smooth edge auto-scroll while holding a dragged card near top/bottom of the list.
    LaunchedEffect(draggedSerial) {
        val serial = draggedSerial ?: return@LaunchedEffect
        var lastFrameNanos = 0L
        while (isActive && draggedSerial == serial) {
            val frameNanos = withFrameNanos { it }
            val dtSec = if (lastFrameNanos == 0L) 0f else ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceAtMost(0.05f)
            lastFrameNanos = frameNanos
            if (dtSec <= 0f) continue

            val viewportHeight = listState.layoutInfo.viewportSize.height.toFloat()
            if (viewportHeight <= 0f) continue

            val scrollFraction = when {
                pointerY > viewportHeight - edgeThresholdPx && listState.canScrollForward -> {
                    ((pointerY - (viewportHeight - edgeThresholdPx)) / edgeThresholdPx).coerceIn(0f, 1f)
                }
                pointerY < edgeThresholdPx && listState.canScrollBackward -> {
                    -((edgeThresholdPx - pointerY) / edgeThresholdPx).coerceIn(0f, 1f)
                }
                else -> 0f
            }

            if (scrollFraction != 0f) {
                val consumed = listState.scrollBy(scrollFraction * maxAutoScrollPxPerSec * dtSec)
                if (consumed != 0f) {
                    draggedOffset += consumed
                    checkAndApplySwap(serial)
                }
            }
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IrisEmblem(size = 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Iris", style = MaterialTheme.typography.headlineSmallEmphasized)
                    }
                },
                actions = {
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = onRefresh, enabled = !refreshing) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Обновить")
                    }
                    Surface(
                        onClick = onOpenSettings,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .size(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = login.take(1).uppercase(),
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            Column {
                if (devices.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Камеры", style = MaterialTheme.typography.displaySmall)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).background(
                                    if (offline > 0) LocalIrisSemantics.current.warning else LocalIrisSemantics.current.online,
                                    CircleShape,
                                ))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "$online из ${devices.size} в сети",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                            CameraLayout.entries.forEach { mode ->
                                val shapes = when (mode) {
                                    CameraLayout.OVERVIEW -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    CameraLayout.GRID -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                    CameraLayout.LIST -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                }
                                FilledTonalToggleButton(
                                    checked = layout == mode,
                                    onCheckedChange = { layout = mode },
                                    shapes = shapes,
                                    modifier = Modifier.width(48.dp),
                                    contentPadding = PaddingValues(0.dp),
                                ) {
                                    when (mode) {
                                        CameraLayout.OVERVIEW -> Icon(Icons.Rounded.Dashboard, "Обзор")
                                        CameraLayout.GRID -> Icon(Icons.Rounded.GridView, "Сетка")
                                        CameraLayout.LIST -> Icon(Icons.Rounded.ViewAgenda, "Список и порядок камер")
                                    }
                                }
                            }
                        }
                    }
                }
                if (devices.isEmpty()) {
                    ExpressiveStateView(
                        icon = Icons.Rounded.VideocamOff,
                        title = "Камер пока нет",
                        detail = "На этом аккаунте iCSee не найдено устройств. Добавьте камеру в аккаунт и обновите список.",
                        actionLabel = "Обновить",
                        onAction = onRefresh,
                        modifier = Modifier.padding(top = 32.dp),
                    )
                } else if (layout != CameraLayout.LIST) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp, end = 16.dp, top = 8.dp,
                            bottom = bottomBarPadding.calculateBottomPadding() + 16.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val featured = devices.first().takeIf { layout == CameraLayout.OVERVIEW }
                        items(
                            devices,
                            key = { it.serial },
                            span = { GridItemSpan(if (it == featured) maxLineSpan else 1) },
                        ) { device ->
                            val file = snapshots.thumbnailFile(device.serial)
                            CameraCard(
                                device = device,
                                status = statuses[device.serial] ?: CameraReachability.CHECKING,
                                recording = device.serial in recording,
                                thumbnailFile = file.takeIf { it.exists() },
                                thumbnailVersion = thumbVersions[device.serial] ?: file.lastModified(),
                                compact = device != featured,
                                featured = device == featured,
                                modifier = Modifier.animateItem(),
                                onClick = { onOpenCamera(device) },
                                onEvents = { onEvents(device) },
                                onArchive = { onArchive(device) },
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { offset ->
                                        if (currentDevices.size <= 1) return@detectDragGesturesAfterLongPress
                                        val layoutInfo = listState.layoutInfo
                                        val contentY = offset.y + layoutInfo.viewportStartOffset
                                        val hit = layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                            contentY >= item.offset && contentY <= item.offset + item.size
                                        }
                                        val serial = hit?.key as? String ?: return@detectDragGesturesAfterLongPress
                                        draggedSerial = serial
                                        draggedOffset = 0f
                                        pointerY = offset.y
                                        currentOnDraggingChange(true)
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragEnd = {
                                        draggedSerial = null
                                        draggedOffset = 0f
                                        currentOnDraggingChange(false)
                                    },
                                    onDragCancel = {
                                        draggedSerial = null
                                        draggedOffset = 0f
                                        currentOnDraggingChange(false)
                                    },
                                    onDrag = { change, dragAmount ->
                                        val serial = draggedSerial ?: return@detectDragGesturesAfterLongPress
                                        change.consume()
                                        draggedOffset += dragAmount.y
                                        pointerY += dragAmount.y
                                        checkAndApplySwap(serial)
                                    },
                                )
                            },
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = bottomBarPadding.calculateBottomPadding() + 24.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(devices, key = { it.serial }) { device ->
                            val isDragged = draggedSerial == device.serial
                            val reachability = statuses[device.serial] ?: CameraReachability.CHECKING
                            val thumbFile = snapshots.thumbnailFile(device.serial)
                            val thumbVersion = thumbVersions[device.serial] ?: thumbFile.lastModified()
                            CameraCard(
                                device = device,
                                status = reachability,
                                recording = device.serial in recording,
                                thumbnailFile = thumbFile.takeIf { it.exists() },
                                thumbnailVersion = thumbVersion,
                                onEvents = { onEvents(device) },
                                onArchive = { onArchive(device) },
                                isDragged = isDragged,
                                dragOffsetY = if (isDragged) draggedOffset else 0f,
                                onClick = { onOpenCamera(device) },
                                modifier = if (isDragged) Modifier else Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraCard(
    device: CameraDevice,
    status: CameraReachability,
    recording: Boolean,
    thumbnailFile: File?,
    thumbnailVersion: Long,
    compact: Boolean = false,
    featured: Boolean = false,
    isDragged: Boolean = false,
    dragOffsetY: Float = 0f,
    onEvents: () -> Unit,
    onArchive: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val cardShape = if (featured) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.large
    val scale by animateFloatAsState(
        targetValue = if (isDragged) 1.03f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "cameraDragScale",
    )
    val elevation by animateDpAsState(
        targetValue = if (isDragged) 14.dp else 1.dp,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "cameraDragElevation",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isDragged) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "cameraDragBorder",
    )

    Surface(
        onClick = onClick,
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = elevation,
        border = BorderStroke(2.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .zIndex(if (isDragged) 1f else 0f)
            .graphicsLayer {
                translationY = dragOffsetY
                scaleX = scale
                scaleY = scale
            },
    ) {
        Column {
            val overlay = featured || compact
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(when {
                        featured -> 1.42f
                        compact -> 1.08f
                        else -> 16f / 9f
                    })
                    .clip(if (featured) MaterialTheme.shapes.extraLarge else RoundedCornerShape(0.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                            ),
                        ),
                    ),
            ) {
                if (thumbnailFile != null) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(thumbnailFile)
                            .memoryCacheKey("thumb_${device.serial}_$thumbnailVersion")
                            .crossfade(true)
                            .build(),
                        contentDescription = device.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Subtle scrim for badge legibility over real video frames
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Black.copy(alpha = 0.30f),
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.25f),
                                    ),
                                ),
                            ),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(64.dp)
                            .clip(MaterialShapes.Cookie7Sided.toShape())
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Videocam,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                if (overlay) {
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(
                                0.30f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.86f),
                            ),
                        ),
                    )
                    Row(
                        modifier = Modifier.align(Alignment.BottomStart)
                            .padding(if (featured) 20.dp else 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                device.name,
                                style = if (featured) MaterialTheme.typography.headlineSmallEmphasized else MaterialTheme.typography.titleMediumEmphasized,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                previewCaption(thumbnailFile, thumbnailVersion, compact),
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (featured) {
                            Box(
                                Modifier.size(60.dp).clip(MaterialShapes.Cookie7Sided.toShape())
                                    .background(MaterialTheme.colorScheme.primaryFixed),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.PlayArrow, "Эфир", Modifier.size(34.dp), tint = MaterialTheme.colorScheme.onPrimaryFixed)
                            }
                        }
                    }
                }

                // Real reachability status badge (top-start)
                CameraStatusBadge(
                    status = status,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                )

                if (recording) {
                    Surface(
                        shape = CircleShape,
                        color = LocalIrisSemantics.current.liveContainer,
                        modifier = Modifier.align(if (overlay) Alignment.TopEnd else Alignment.BottomEnd).padding(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(7.dp).background(LocalIrisSemantics.current.live, CircleShape))
                            if (!compact) Spacer(Modifier.width(6.dp))
                            if (!compact) Text("Запись", color = LocalIrisSemantics.current.onLiveContainer, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                // Shared access pill (top-end, only if shared)
                if (device.shared && !compact && !(recording && featured)) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Group,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Общая",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            if (featured) {
                Row(
                    Modifier.fillMaxWidth().padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    FilledTonalButton(
                        onClick = onEvents,
                        modifier = Modifier.weight(1f).height(50.dp),
                        shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape, ButtonGroupDefaults.connectedLeadingButtonPressShape),
                        contentPadding = PaddingValues(4.dp),
                    ) {
                        Icon(Icons.Rounded.Notifications, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("События")
                    }
                    FilledTonalButton(
                        onClick = onArchive,
                        modifier = Modifier.weight(1f).height(50.dp),
                        shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedTrailingButtonShape, ButtonGroupDefaults.connectedTrailingButtonPressShape),
                        contentPadding = PaddingValues(4.dp),
                    ) {
                        Icon(Icons.Rounded.History, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Архив")
                    }
                }
            }
            if (!overlay) Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        device.name,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        previewCaption(thumbnailFile, thumbnailVersion, compact),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!compact) {
                    FilledTonalIconButton(shapes = IconButtonDefaults.shapes(), onClick = onEvents) {
                        Icon(Icons.Rounded.Notifications, "События · ${device.name}")
                    }
                    FilledTonalIconButton(shapes = IconButtonDefaults.shapes(), onClick = onArchive) {
                        Icon(Icons.Rounded.History, "Архив · ${device.name}")
                    }
                }
            }
        }
    }
}

private fun previewCaption(file: File?, version: Long, compact: Boolean): String {
    if (file == null) return "Нет снимка"
    val time = Instant.ofEpochMilli(version).atZone(ZoneId.systemDefault())
    return (if (compact) "" else "Снимок · ") + time.format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
}

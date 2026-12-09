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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import kotlinx.coroutines.isActive
import java.io.File

@Composable
fun HomeScreen(
    login: String,
    devices: List<CameraDevice>,
    statuses: Map<String, CameraReachability>,
    thumbVersions: Map<String, Long>,
    snapshots: SnapshotStore,
    refreshing: Boolean,
    onDraggingChange: (Boolean) -> Unit = {},
    onReorderCameras: (List<String>) -> Unit,
    onOpenCamera: (CameraDevice) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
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
            LargeTopAppBar(
                title = {
                    Text(
                        text = "Камеры",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !refreshing) {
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
            if (devices.isEmpty()) {
                ExpressiveStateView(
                    icon = Icons.Rounded.VideocamOff,
                    title = "Камер пока нет",
                    detail = "На этом аккаунте iCSee не найдено устройств. Добавьте камеру в аккаунт и обновите список.",
                    actionLabel = "Обновить",
                    onAction = onRefresh,
                    modifier = Modifier.padding(top = 32.dp),
                )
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
                            thumbnailFile = thumbFile.takeIf { it.exists() },
                            thumbnailVersion = thumbVersion,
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

@Composable
private fun CameraCard(
    device: CameraDevice,
    status: CameraReachability,
    thumbnailFile: File?,
    thumbnailVersion: Long,
    isDragged: Boolean,
    dragOffsetY: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val cardShape = RoundedCornerShape(28.dp)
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
            // 16:9 visual preview banner (cached last camera frame or clean tonal artwork)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9.5f)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(20.dp))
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

                // Real reachability status badge (top-start)
                CameraStatusBadge(
                    status = status,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                )

                // Shared access pill (top-end, only if shared)
                if (device.shared) {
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

            // Footer with camera title & expressive CTA
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 14.dp, top = 4.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = device.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (device.shared) "Доступ по приглашению" else "Моё устройство",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                FilledTonalButton(
                    onClick = onClick,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Эфир")
                }
            }
        }
    }
}

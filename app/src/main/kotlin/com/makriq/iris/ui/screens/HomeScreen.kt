package com.makriq.iris.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import com.makriq.iris.ui.theme.LocalIrisSemantics
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun HomeScreen(
    login: String,
    devices: List<CameraDevice>,
    statuses: Map<String, CameraReachability>,
    thumbVersions: Map<String, Long>,
    snapshots: SnapshotStore,
    refreshing: Boolean,
    reordering: Boolean,
    onReorderingChange: (Boolean) -> Unit,
    onReorderCameras: (List<String>) -> Unit,
    onOpenCamera: (CameraDevice) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val haptic = LocalHapticFeedback.current
    val canReorder = devices.size > 1

    BackHandler(enabled = reordering) {
        onReorderingChange(false)
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = {
                    Column {
                        Text(
                            text = if (reordering) "Порядок камер" else "Камеры",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (reordering) {
                        FilledTonalButton(
                            onClick = { onReorderingChange(false) },
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier.padding(end = 12.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Готово")
                        }
                    } else {
                        if (canReorder) {
                            IconButton(onClick = { onReorderingChange(true) }) {
                                Icon(
                                    Icons.Rounded.SwapVert,
                                    contentDescription = "Изменить порядок камер",
                                )
                            }
                        }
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
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(top = innerPadding.calculateTopPadding())

        if (devices.isEmpty()) {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = onRefresh,
                modifier = contentModifier,
            ) {
                ExpressiveStateView(
                    icon = Icons.Rounded.VideocamOff,
                    title = "Камер пока нет",
                    detail = "На этом аккаунте iCSee не найдено устройств. Добавьте камеру в аккаунт и обновите список.",
                    actionLabel = "Обновить",
                    onAction = onRefresh,
                    modifier = Modifier.padding(top = 32.dp),
                )
            }
        } else {
            val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            AnimatedContent(
                targetState = reordering,
                transitionSpec = { fadeIn(effectsSpec) togetherWith fadeOut(effectsSpec) },
                modifier = contentModifier,
                label = "homeReorderTransition",
            ) { isReordering ->
                if (isReordering) {
                    ReorderableCameraList(
                        devices = devices,
                        statuses = statuses,
                        thumbVersions = thumbVersions,
                        snapshots = snapshots,
                        onReorderCameras = onReorderCameras,
                        bottomBarPadding = bottomBarPadding,
                    )
                } else {
                    PullToRefreshBox(
                        isRefreshing = refreshing,
                        onRefresh = onRefresh,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 8.dp,
                                bottom = bottomBarPadding.calculateBottomPadding() + 24.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            items(devices, key = { it.serial }) { device ->
                                val reachability = statuses[device.serial] ?: CameraReachability.CHECKING
                                val thumbFile = snapshots.thumbnailFile(device.serial)
                                val thumbVersion = thumbVersions[device.serial] ?: thumbFile.lastModified()
                                CameraCard(
                                    device = device,
                                    status = reachability,
                                    thumbnailFile = thumbFile.takeIf { it.exists() },
                                    thumbnailVersion = thumbVersion,
                                    onClick = { onOpenCamera(device) },
                                    onLongClick = if (canReorder) {
                                        {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onReorderingChange(true)
                                        }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.animateItem(),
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
private fun ReorderableCameraList(
    devices: List<CameraDevice>,
    statuses: Map<String, CameraReachability>,
    thumbVersions: Map<String, Long>,
    snapshots: SnapshotStore,
    onReorderCameras: (List<String>) -> Unit,
    bottomBarPadding: PaddingValues,
) {
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val edgeThresholdPx = with(density) { 64.dp.toPx() }
    val autoScrollStepPx = with(density) { 14.dp.toPx() }

    val currentDevices by rememberUpdatedState(devices)
    val currentOnReorder by rememberUpdatedState(onReorderCameras)

    var draggedSerial by remember { mutableStateOf<String?>(null) }
    var draggedOffset by remember { mutableFloatStateOf(0f) }

    fun handleDragStart(serial: String) {
        draggedSerial = serial
        draggedOffset = 0f
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun handleDragDelta(serial: String, deltaY: Float) {
        if (draggedSerial != serial) return
        draggedOffset += deltaY

        val list = currentDevices
        val currentIndex = list.indexOfFirst { it.serial == serial }
        if (currentIndex < 0) return

        val layoutInfo = listState.layoutInfo
        val visible = layoutInfo.visibleItemsInfo
        val draggedInfo = visible.firstOrNull { it.key == serial } ?: return
        val visualCenter = draggedInfo.offset + draggedInfo.size / 2f + draggedOffset

        if (draggedOffset > 0f && currentIndex < list.lastIndex) {
            val nextInfo = visible.firstOrNull { it.index == currentIndex + 1 }
            if (nextInfo != null && visualCenter > nextInfo.offset + nextInfo.size / 2f) {
                currentOnReorder(CameraOrder.move(list.map { it.serial }, currentIndex, currentIndex + 1))
                draggedOffset -= (nextInfo.offset - draggedInfo.offset)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        } else if (draggedOffset < 0f && currentIndex > 0) {
            val prevInfo = visible.firstOrNull { it.index == currentIndex - 1 }
            if (prevInfo != null && visualCenter < prevInfo.offset + prevInfo.size / 2f) {
                currentOnReorder(CameraOrder.move(list.map { it.serial }, currentIndex, currentIndex - 1))
                draggedOffset += (draggedInfo.offset - prevInfo.offset)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }

        val visualTop = draggedInfo.offset + draggedOffset
        val visualBottom = visualTop + draggedInfo.size
        when {
            visualBottom > layoutInfo.viewportEndOffset - edgeThresholdPx -> {
                scope.launch { listState.scrollBy(autoScrollStepPx) }
            }
            visualTop < layoutInfo.viewportStartOffset + edgeThresholdPx -> {
                scope.launch { listState.scrollBy(-autoScrollStepPx) }
            }
        }
    }

    fun handleDragEnd() {
        draggedSerial = null
        draggedOffset = 0f
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = "Перетаскивайте за значок или меняйте порядок стрелками",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 6.dp,
                bottom = bottomBarPadding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(devices, key = { _, device -> device.serial }) { index, device ->
                val isDragged = draggedSerial == device.serial
                val reachability = statuses[device.serial] ?: CameraReachability.CHECKING
                val thumbFile = snapshots.thumbnailFile(device.serial)
                val thumbVersion = thumbVersions[device.serial] ?: thumbFile.lastModified()

                ReorderableCameraRow(
                    device = device,
                    status = reachability,
                    thumbnailFile = thumbFile.takeIf { it.exists() },
                    thumbnailVersion = thumbVersion,
                    canMoveUp = index > 0,
                    canMoveDown = index < devices.lastIndex,
                    isDragged = isDragged,
                    dragOffsetY = if (isDragged) draggedOffset else 0f,
                    onMoveUp = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onReorderCameras(CameraOrder.move(devices.map { it.serial }, index, index - 1))
                    },
                    onMoveDown = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onReorderCameras(CameraOrder.move(devices.map { it.serial }, index, index + 1))
                    },
                    onDragStart = { handleDragStart(device.serial) },
                    onDragDelta = { delta -> handleDragDelta(device.serial, delta) },
                    onDragEnd = ::handleDragEnd,
                    modifier = if (isDragged) Modifier else Modifier.animateItem(),
                )
            }
        }
    }
}

@Composable
private fun ReorderableCameraRow(
    device: CameraDevice,
    status: CameraReachability,
    thumbnailFile: File?,
    thumbnailVersion: Long,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    isDragged: Boolean,
    dragOffsetY: Float,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val semantics = LocalIrisSemantics.current
    val scale by animateFloatAsState(
        targetValue = if (isDragged) 1.02f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "reorderScale",
    )
    val elevation by animateDpAsState(
        targetValue = if (isDragged) 10.dp else 1.dp,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "reorderElevation",
    )
    val containerColor by animateColorAsState(
        targetValue = if (isDragged) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "reorderContainer",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isDragged) {
            MaterialTheme.colorScheme.primary
        } else {
            Color.Transparent
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "reorderBorder",
    )

    val statusDotColor = when (status) {
        CameraReachability.ONLINE -> semantics.online
        CameraReachability.OFFLINE -> MaterialTheme.colorScheme.error
        CameraReachability.CHECKING, CameraReachability.UNKNOWN -> MaterialTheme.colorScheme.outline
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = containerColor,
        shadowElevation = elevation,
        border = BorderStroke(1.5.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .zIndex(if (isDragged) 1f else 0f)
            .graphicsLayer {
                translationY = dragOffsetY
                scaleX = scale
                scaleY = scale
            }
            .pointerInput(device.serial) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { onDragStart() },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDragDelta(dragAmount.y)
                    },
                )
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Immediate drag handle (no long-press delay needed)
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .pointerInput(device.serial) {
                        detectDragGestures(
                            onDragStart = { onDragStart() },
                            onDragEnd = { onDragEnd() },
                            onDragCancel = { onDragEnd() },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                onDragDelta(dragAmount.y)
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragHandle,
                    contentDescription = "Перетащить",
                    tint = if (isDragged) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            // Compact 16:9 thumbnail preview
            Box(
                modifier = Modifier
                    .width(76.dp)
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                            ),
                        ),
                    ),
                contentAlignment = Alignment.Center,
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
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusDotColor),
                    )
                    Text(
                        text = if (device.shared) "Общая" else "Моё устройство",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Quick single-tap reorder buttons
            IconButton(
                onClick = onMoveUp,
                enabled = canMoveUp,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = "Переместить выше",
                )
            }
            IconButton(
                onClick = onMoveDown,
                enabled = canMoveDown,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Переместить ниже",
                )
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
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val cardShape = RoundedCornerShape(28.dp)

    ElevatedCard(
        shape = cardShape,
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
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

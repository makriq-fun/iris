package com.makriq.iris.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.ControlCamera
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.makriq.iris.media.PlayPhase
import com.makriq.iris.media.PlaybackState
import com.makriq.iris.media.ArchiveTimeline
import com.makriq.iris.media.atTime
import com.makriq.iris.media.clockAt
import com.makriq.iris.media.eventStart
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.StreamQuality
import com.makriq.iris.ui.components.LiveBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class LensViewMode(val label: String) {
    BOTH("Обе"),
    TOP("Верх"),
    BOTTOM("Низ"),
}

internal fun computeEffectiveVideoAspect(
    baseAspect: Float?,
    isDualLensVertical: Boolean,
    lensMode: LensViewMode,
): Float {
    val validBase = baseAspect?.takeIf { it.isFinite() && it > 0f }
    return if (validBase != null) {
        if (isDualLensVertical && lensMode != LensViewMode.BOTH) {
            (validBase * 2f).coerceIn(1.2f, 2.4f)
        } else {
            validBase.coerceIn(0.65f, 2.4f)
        }
    } else if (isDualLensVertical && lensMode == LensViewMode.BOTH) {
        8f / 9f
    } else {
        16f / 9f
    }
}

@Composable
fun LiveScreen(
    device: CameraDevice,
    cameras: List<CameraDevice>,
    onSwitchCamera: suspend (String, Long) -> Boolean,
    isNodeMode: Boolean,
    state: PlaybackState,
    initialLensMode: LensViewMode = LensViewMode.BOTH,
    onBack: () -> Unit,
    onAttachSurface: (Surface?) -> Unit,
    onQuality: (StreamQuality) -> Unit,
    onToggleAudio: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onCycleSpeed: () -> Unit,
    timeline: ArchiveTimeline,
    onSeekTime: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onPlayNextArchive: () -> Unit,
    onClearInfoMessage: () -> Unit,
    onSaveSnapshot: suspend (Bitmap) -> Boolean,
    onSaveCurrentNodeRecording: suspend () -> Boolean,
    onToggleCurrentPin: suspend () -> Boolean?,
    onUpdateThumbnail: (Bitmap) -> Unit,
    onPtz: (PtzDirection, Boolean) -> Unit,
    onRetry: () -> Unit,
    onReturnToLive: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val textureRef = remember { arrayOfNulls<TextureView>(1) }
    val surfaceRef = remember { arrayOfNulls<Surface>(1) }

    var showStats by remember { mutableStateOf(false) }
    var showPtz by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var fullscreenControlsVisible by remember { mutableStateOf(true) }
    var lensMode by remember(device.serial, initialLensMode) { mutableStateOf(initialLensMode) }

    var userScale by remember { mutableFloatStateOf(1f) }
    var userOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(lensMode, isFullscreen) {
        userScale = 1f
        userOffset = Offset.Zero
    }

    LaunchedEffect(state.infoMessage) {
        val msg = state.infoMessage
        if (!msg.isNullOrBlank()) {
            onClearInfoMessage()
            snackbar.showSnackbar(msg)
        }
    }

    // One-off Home thumbnail update 1.5s after first rendered live frame (no per-frame overhead).
    LaunchedEffect(state.phase, state.isLive) {
        if (state.phase is PlayPhase.Streaming && state.isLive) {
            delay(1_500L)
            textureRef[0]?.bitmap?.let { raw ->
                // For vertical dual-lens streams, save the top wide-angle lens for the 16:9 Home preview.
                val preview = if (state.isDualLensVertical && raw.height > raw.width) {
                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height / 2)
                } else {
                    raw
                }
                onUpdateThumbnail(preview)
            }
        }
    }

    DisposableEffect(isFullscreen) {
        val activity = context as? Activity
        val window = activity?.window
        if (isFullscreen && window != null) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else if (window != null) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (isFullscreen && window != null) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onAttachSurface(null)
            surfaceRef[0]?.release()
            surfaceRef[0] = null
        }
    }

    BackHandler(enabled = isFullscreen) {
        isFullscreen = false
    }

    val takeSnapshot: () -> Unit = {
        val raw = textureRef[0]?.bitmap
        if (raw == null) {
            scope.launch { snackbar.showSnackbar("Дождитесь загрузки видео") }
        } else {
            val captured = when {
                !state.isDualLensVertical || lensMode == LensViewMode.BOTH -> raw
                lensMode == LensViewMode.TOP -> Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height / 2)
                else -> Bitmap.createBitmap(raw, 0, raw.height / 2, raw.width, raw.height - raw.height / 2)
            }
            scope.launch {
                val ok = onSaveSnapshot(captured)
                snackbar.showSnackbar(
                    if (ok) "Снимок сохранён в Pictures/Iris" else "Не удалось сохранить снимок",
                )
            }
        }
    }

    // Single movable TextureView slot shared between portrait and fullscreen so toggling
    // fullscreen NEVER tears down the Surface or restarts MediaCodec!
    val sharedTexture = remember {
        movableContentOf { effectiveAspect: Float?, activeLensMode: LensViewMode, isDualVertical: Boolean, isFull: Boolean ->
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { tv ->
                        textureRef[0] = tv
                        tv.clipToOutline = true
                        tv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                            val viewTv = v as TextureView
                            val mode = (viewTv.tag as? LensViewMode) ?: LensViewMode.BOTH
                            applyLensTransform(viewTv, mode)
                        }
                        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                surfaceRef[0]?.release()
                                val surface = Surface(st)
                                surfaceRef[0] = surface
                                onAttachSurface(surface)
                                val mode = (tv.tag as? LensViewMode) ?: LensViewMode.BOTH
                                applyLensTransform(tv, mode)
                            }

                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                val mode = (tv.tag as? LensViewMode) ?: LensViewMode.BOTH
                                applyLensTransform(tv, mode)
                            }

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                onAttachSurface(null)
                                surfaceRef[0]?.release()
                                surfaceRef[0] = null
                                return true
                            }

                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                },
                update = { tv ->
                    val effectiveMode = if (isDualVertical) activeLensMode else LensViewMode.BOTH
                    tv.tag = effectiveMode
                    applyLensTransform(tv, effectiveMode)
                },
                modifier = (if (isFull && effectiveAspect != null) {
                    Modifier.aspectRatio(
                        ratio = effectiveAspect,
                        matchHeightConstraintsFirst = true,
                    )
                } else {
                    Modifier.fillMaxSize()
                })
                    .clipToBounds()
                    .graphicsLayer {
                        scaleX = userScale
                        scaleY = userScale
                        translationX = userOffset.x
                        translationY = userOffset.y
                    },
            )
        }
    }

    // For a stacked 2304x2592 (8:9) dual-lens frame, each lens is exact 16:9 (aspect * 2f).
    val targetAspect = computeEffectiveVideoAspect(
        baseAspect = state.videoAspect,
        isDualLensVertical = state.isDualLensVertical,
        lensMode = lensMode,
    )
    val animatedAspect by animateFloatAsState(
        targetValue = targetAspect,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "videoAspect",
    )
    val effectiveAspect = state.videoAspect?.let { targetAspect }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = if (isFullscreen) Color.Black else MaterialTheme.colorScheme.background,
    ) { _ ->
        if (isFullscreen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                VideoViewportContainer(
                    state = state,
                    isFullscreen = true,
                    showDualLensSeam = state.isDualLensVertical && lensMode == LensViewMode.BOTH && userScale <= 1.05f,
                    onTap = { fullscreenControlsVisible = !fullscreenControlsVisible },
                    onDoubleTap = {
                        if (userScale > 1.1f) {
                            userScale = 1f
                            userOffset = Offset.Zero
                        } else {
                            userScale = 2.2f
                        }
                    },
                    onTransform = { pan, zoom ->
                        val next = (userScale * zoom).coerceIn(1f, 4f)
                        userScale = next
                        userOffset = if (next > 1.02f) userOffset + pan else Offset.Zero
                    },
                    onQuality = onQuality,
                    onRetry = onRetry,
                    onNext = onPlayNextArchive,
                    onReturnToLive = onReturnToLive,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    sharedTexture(effectiveAspect, lensMode, state.isDualLensVertical, true)
                }

                AnimatedVisibility(
                    visible = fullscreenControlsVisible,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { isFullscreen = false },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = Color.Black.copy(alpha = 0.55f),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Выйти из полного экрана")
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = device.name,
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = Color.White,
                            )
                            Spacer(Modifier.weight(1f))
                            if (state.isDualLensVertical && state.phase is PlayPhase.Streaming) {
                                Surface(
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = 0.56f),
                                    modifier = Modifier.padding(end = 10.dp),
                                ) {
                                    Row(Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        LensViewMode.entries.forEach { mode ->
                                            QualityPill(mode.label, lensMode == mode) { lensMode = mode }
                                        }
                                    }
                                }
                            }
                            if (state.isLive && state.phase is PlayPhase.Streaming) {
                                Surface(
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = 0.56f),
                                    modifier = Modifier.padding(end = 10.dp),
                                ) {
                                    Row(Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        QualityPill("HD", state.quality == StreamQuality.HD) { onQuality(StreamQuality.HD) }
                                        QualityPill("SD", state.quality == StreamQuality.SD) { onQuality(StreamQuality.SD) }
                                    }
                                }
                            }
                            if (state.phase is PlayPhase.Streaming && state.isLive) {
                                LiveBadge()
                            }
                        }

                        LiveFloatingToolbar(
                            audioOn = state.audioOn,
                            ptzOpen = showPtz,
                            isFullscreen = true,
                            isLive = state.isLive,
                            onToggleAudio = onToggleAudio,
                            onSnapshot = takeSnapshot,
                            onTogglePtz = { showPtz = !showPtz },
                            onToggleFullscreen = { isFullscreen = false },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 18.dp),
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                LiveTopBar(
                    cameraName = device.name,
                    cameras = cameras.filter { it.serial != device.serial },
                    onCamera = { serial ->
                        val time = state.clipStartMs + state.positionMs
                        scope.launch {
                            if (!onSwitchCamera(serial, time)) {
                                snackbar.showSnackbar("Нет доступной записи в ${clockAt(time)}")
                            }
                        }
                    },
                    state = state,
                    onBack = onBack,
                    onReturnToLive = onReturnToLive,
                )

                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(max = maxHeight)
                            .aspectRatio(animatedAspect, matchHeightConstraintsFirst = false)
                            .clip(RoundedCornerShape(28.dp))
                            .background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        VideoViewportContainer(
                            state = state,
                            isNodeMode = isNodeMode,
                            isFullscreen = false,
                            showDualLensSeam = state.isDualLensVertical &&
                                lensMode == LensViewMode.BOTH &&
                                userScale <= 1.05f,
                            showStats = showStats,
                            onTap = { showStats = !showStats },
                            onDoubleTap = {
                                if (userScale > 1.1f) {
                                    userScale = 1f
                                    userOffset = Offset.Zero
                                } else {
                                    userScale = 2.2f
                                }
                            },
                            onTransform = { pan, zoom ->
                                val next = (userScale * zoom).coerceIn(1f, 4f)
                                userScale = next
                                userOffset = if (next > 1.02f) userOffset + pan else Offset.Zero
                            },
                            onQuality = onQuality,
                            onRetry = onRetry,
                            onNext = onPlayNextArchive,
                            onReturnToLive = onReturnToLive,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            sharedTexture(effectiveAspect, lensMode, state.isDualLensVertical, false)
                        }
                        if (state.isLive && state.phase is PlayPhase.Streaming) {
                            IconButton(
                                onClick = { isFullscreen = true },
                                shapes = IconButtonDefaults.shapes(),
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = Color.Black.copy(alpha = 0.55f),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(12.dp),
                            ) {
                                Icon(Icons.Rounded.Fullscreen, contentDescription = "Во весь экран")
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = state.isDualLensVertical,
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                        expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        DualLensSwitcher(
                            selected = lensMode,
                            onSelect = { lensMode = it },
                        )
                    }
                }

                AnimatedVisibility(
                    visible = state.isSeekable && !state.isLive && state.durationMs > 0L,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    NodeSeekBar(
                        timeline = timeline,
                        start = state.clipStartMs,
                        onSeekTime = { target ->
                            if (timeline.clips.atTime(target) != null) onSeekTime(target)
                            else scope.launch {
                                val next = timeline.clips.firstOrNull { it.startEpochMs > target }
                                snackbar.currentSnackbarData?.dismiss()
                                val result = snackbar.showSnackbar(
                                    "Нет записи в ${clockAt(target)}",
                                    next?.let { "С ${clockAt(it.startEpochMs)}" },
                                    duration = androidx.compose.material3.SnackbarDuration.Short,
                                )
                                if (next != null && result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                    onSeekTime(next.startEpochMs)
                                }
                            }
                        },
                        positionMs = state.positionMs,
                        durationMs = state.durationMs,
                        isPaused = state.isMediaPaused,
                        playbackSpeed = state.playbackSpeed,
                        automaticSpeed = state.automaticSpeed,
                        isPinned = state.isCurrentPinned,
                        hasNextArchive = state.hasNextArchive,
                        onTogglePlayPause = onTogglePlayPause,
                        onCycleSpeed = onCycleSpeed,
                        onSeekTo = onSeekTo,
                        onPlayNext = onPlayNextArchive,
                        onTogglePin = {
                            scope.launch {
                                val confirmed = onToggleCurrentPin()
                                if (confirmed != null) {
                                    snackbar.showSnackbar(
                                        if (confirmed) "Запись закреплена (защищена от удаления)" else "Запись откреплена",
                                    )
                                }
                            }
                        },
                        onDownload = {
                            scope.launch {
                                val ok = onSaveCurrentNodeRecording()
                                snackbar.showSnackbar(
                                    if (ok) "Видео сохранено в Movies/Iris" else "Не удалось сохранить видео",
                                )
                            }
                        },
                    )
                }

                if (state.isLive && timeline.origin > 0) {
                    val start = timeline.clips.eventStart(timeline.origin)
                    FilledTonalButton(onClick = { start?.let(onSeekTime) }, enabled = start != null) {
                        Text(if (start == null) "Запись события пока недоступна" else "К событию · ${clockAt(timeline.origin)}")
                    }
                }
                AnimatedVisibility(
                    visible = showPtz && state.isLive,
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                        expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                ) {
                    PtzPad(
                        active = state.ptzActive,
                        onPtz = onPtz,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.isLive) {
                        LiveExpressiveBottomBar(
                            audioOn = state.audioOn,
                            ptzOpen = showPtz,
                            onAudio = onToggleAudio,
                            onPhoto = takeSnapshot,
                            onPtz = { showPtz = !showPtz },
                        )
                    } else {
                        LiveFloatingToolbar(
                            audioOn = state.audioOn,
                            ptzOpen = showPtz,
                            isFullscreen = false,
                            isLive = state.isLive,
                            onToggleAudio = onToggleAudio,
                            onSnapshot = takeSnapshot,
                            onTogglePtz = { showPtz = !showPtz },
                            onToggleFullscreen = { isFullscreen = true },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Maps either the full buffer (`BOTH`), exact top half (`TOP`), or exact bottom half (`BOTTOM`)
 * into the [TextureView] bounds with zero horizontal cropping and zero black margins.
 */
private fun applyLensTransform(tv: TextureView, mode: LensViewMode) {
    val matrix = Matrix()
    when (mode) {
        LensViewMode.BOTH -> Unit
        LensViewMode.TOP -> {
            matrix.setScale(1f, 2f)
        }
        LensViewMode.BOTTOM -> {
            matrix.setScale(1f, 2f)
            matrix.postTranslate(0f, -tv.height.toFloat())
        }
    }
    tv.setTransform(matrix)
}

@Composable
private fun LiveTopBar(
    cameraName: String,
    cameras: List<CameraDevice>,
    onCamera: (String) -> Unit,
    state: PlaybackState,
    onBack: () -> Unit,
    onReturnToLive: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(shapes = IconButtonDefaults.shapes(), onClick = onBack) {
            Icon(
                Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Назад",
                tint = colors.onBackground,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = cameraName,
                style = MaterialTheme.typography.titleLarge,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when (val phase = state.phase) {
                    is PlayPhase.Streaming -> if (state.isLive) {
                        "Прямой эфир"
                    } else {
                        if (state.clipStartMs > 0) {
                            val day = java.time.Instant.ofEpochMilli(state.clipStartMs + state.positionMs)
                                .atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                            listOfNotNull("Архив", formatArchiveDayChip(day), state.resolution).joinToString(" · ")
                        } else "Архив · ${state.recording?.startTime?.substringAfter(' ').orEmpty()}"
                    }
                    is PlayPhase.Connecting -> phase.stage
                    is PlayPhase.PlaybackFinished -> "Запись завершена"
                    is PlayPhase.Paused -> "Пауза"
                    is PlayPhase.Failed -> "Ошибка подключения"
                    PlayPhase.Idle -> "Подготовка"
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (state.clipStartMs > 0 && cameras.isNotEmpty()) {
            var expanded by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { expanded = true }) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "Другая камера в это время")
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    cameras.forEach { camera ->
                        DropdownMenuItem(text = { Text(camera.name) }, onClick = {
                            expanded = false
                            onCamera(camera.serial)
                        })
                    }
                }
            }
        }
        if (state.phase is PlayPhase.Streaming && state.isLive) {
            LiveBadge()
        } else if (!state.isLive) {
            FilledTonalButton(
                onClick = onReturnToLive,
                shapes = ButtonDefaults.shapes(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("В эфир", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun VideoViewportContainer(
    state: PlaybackState,
    isNodeMode: Boolean = false,
    showStats: Boolean = false,
    isFullscreen: Boolean,
    showDualLensSeam: Boolean = false,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onTransform: (pan: Offset, zoom: Float) -> Unit,
    onQuality: (StreamQuality) -> Unit,
    onRetry: () -> Unit,
    onNext: () -> Unit,
    onReturnToLive: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .pointerInput(isFullscreen) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { onDoubleTap() },
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    onTransform(pan, zoom)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        content()

        if (state.phase is PlayPhase.Streaming) {
            if (showDualLensSeam) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.5.dp)
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.72f)),
                )
            }

            if (isFullscreen) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .align(Alignment.TopCenter)
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.42f), Color.Transparent))),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.48f)))),
                )
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(68.dp)
                        .align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.42f)))),
                )
                val telemetryText = buildString {
                    if (state.fps > 0 || !state.isSeekable) {
                        append("${state.fps} fps")
                        if (state.kbps > 0) append(" · ${state.kbps} КБ/с")
                    }
                    state.resolution?.let {
                        if (isNotEmpty()) append(" · ")
                        append(it)
                    }
                }
                if (showStats && telemetryText.isNotEmpty()) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.56f),
                        contentColor = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = telemetryText,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
                if (state.isLive) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.56f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp),
                    ) {
                        Row(Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            QualityPill("HD", state.quality == StreamQuality.HD) { onQuality(StreamQuality.HD) }
                            QualityPill("SD", state.quality == StreamQuality.SD) { onQuality(StreamQuality.SD) }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = state.phase !is PlayPhase.Streaming,
            enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
            exit = fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.80f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier.padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    when (val phase = state.phase) {
                        is PlayPhase.Failed -> {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(40.dp),
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = phase.error.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = phase.error.detail,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.78f),
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(20.dp))
                            Button(onClick = onRetry, shapes = ButtonDefaults.shapes()) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Повторить")
                            }
                        }

                        is PlayPhase.PlaybackFinished -> {
                            Icon(
                                imageVector = Icons.Rounded.Replay,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(38.dp),
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = if (state.nextStartMs != null) "Перерыв в записи" else "Конец доступной записи",
                                style = MaterialTheme.typography.titleLarge,
                                color = Color.White,
                            )
                            Spacer(Modifier.height(18.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                FilledTonalButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) {
                                    Text("Повторить")
                                }
                                val next = state.nextStartMs
                                Button(onClick = if (next != null) onNext else onReturnToLive, shapes = ButtonDefaults.shapes()) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (next != null) "С ${clockAt(next)}" else "В прямой эфир")
                                }
                            }
                        }

                        is PlayPhase.Paused -> {
                            Text(
                                text = "Воспроизведение на паузе",
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = Color.White,
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = onRetry, shapes = ButtonDefaults.shapes()) {
                                Text("Продолжить")
                            }
                        }

                        else -> {
                            ContainedLoadingIndicator()
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = (phase as? PlayPhase.Connecting)?.stage ?: "Подключение",
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DualLensSwitcher(
    selected: LensViewMode,
    onSelect: (LensViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .widthIn(max = 272.dp)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        LensViewMode.entries.forEachIndexed { idx, mode ->
            val shapes = when (idx) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                LensViewMode.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            FilledTonalToggleButton(
                checked = selected == mode,
                onCheckedChange = { checked ->
                    if (checked && selected != mode) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(mode)
                    }
                },
                shapes = shapes,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(mode.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

@Composable
private fun QualityPill(label: String, selected: Boolean, onClick: () -> Unit) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.85f),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun LiveExpressiveBottomBar(
    audioOn: Boolean,
    ptzOpen: Boolean,
    onAudio: () -> Unit,
    onPhoto: () -> Unit,
    onPtz: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = colors.surfaceContainerHigh,
            toolbarContentColor = colors.onSurface,
        ),
        modifier = modifier,
    ) {
        FilledIconToggleButton(
            checked = audioOn,
            onCheckedChange = { onAudio() },
            shapes = IconButtonDefaults.toggleableShapes(),
            colors = IconButtonDefaults.filledIconToggleButtonColors(
                containerColor = Color.Transparent,
                contentColor = colors.onSurfaceVariant,
                checkedContainerColor = colors.primary,
                checkedContentColor = colors.onPrimary,
            ),
        ) {
            Icon(
                imageVector = if (audioOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                contentDescription = if (audioOn) "Звук" else "Без звука",
            )
        }

        IconButton(shapes = IconButtonDefaults.shapes(), onClick = onPhoto) {
            Icon(Icons.Rounded.PhotoCamera, contentDescription = "Снимок")
        }

        FilledIconToggleButton(
            checked = ptzOpen,
            onCheckedChange = { onPtz() },
            shapes = IconButtonDefaults.toggleableShapes(),
            colors = IconButtonDefaults.filledIconToggleButtonColors(
                containerColor = Color.Transparent,
                contentColor = colors.onSurface,
                checkedContainerColor = colors.primary,
                checkedContentColor = colors.onPrimary,
            ),
        ) {
            Icon(Icons.Rounded.ControlCamera, contentDescription = "Поворот")
        }
    }
}

@Composable
private fun LiveFloatingToolbar(
    audioOn: Boolean,
    ptzOpen: Boolean,
    isFullscreen: Boolean,
    isLive: Boolean,
    onToggleAudio: () -> Unit,
    onSnapshot: () -> Unit,
    onTogglePtz: () -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
        modifier = modifier,
    ) {
        FilledIconToggleButton(
            shapes = IconButtonDefaults.toggleableShapes(),
            checked = audioOn,
            onCheckedChange = { onToggleAudio() },
        ) {
            Icon(
                imageVector = if (audioOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                contentDescription = if (audioOn) "Выключить звук" else "Включить звук",
            )
        }

        IconButton(shapes = IconButtonDefaults.shapes(), onClick = onSnapshot) {
            Icon(Icons.Rounded.PhotoCamera, contentDescription = "Снимок")
        }

        if (isLive) {
            FilledIconToggleButton(
                shapes = IconButtonDefaults.toggleableShapes(),
                checked = ptzOpen,
                onCheckedChange = { onTogglePtz() },
            ) {
                Icon(Icons.Rounded.ControlCamera, contentDescription = "Поворот камеры (PTZ)")
            }
        }

        IconButton(shapes = IconButtonDefaults.shapes(), onClick = onToggleFullscreen) {
            Icon(
                imageVector = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                contentDescription = if (isFullscreen) "Свернуть" else "Во весь экран",
            )
        }
    }
}

@Composable
private fun PtzPad(
    active: PtzDirection?,
    onPtz: (PtzDirection, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(160.dp),
        ) {
            Box(Modifier.fillMaxSize()) {
                PtzDirectionKey(
                    icon = Icons.Rounded.KeyboardArrowUp,
                    direction = PtzDirection.UP,
                    active = active == PtzDirection.UP,
                    onPtz = onPtz,
                    modifier = Modifier.align(Alignment.TopCenter).padding(8.dp),
                )
                PtzDirectionKey(
                    icon = Icons.Rounded.KeyboardArrowDown,
                    direction = PtzDirection.DOWN,
                    active = active == PtzDirection.DOWN,
                    onPtz = onPtz,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
                )
                PtzDirectionKey(
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    direction = PtzDirection.LEFT,
                    active = active == PtzDirection.LEFT,
                    onPtz = onPtz,
                    modifier = Modifier.align(Alignment.CenterStart).padding(8.dp),
                )
                PtzDirectionKey(
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    direction = PtzDirection.RIGHT,
                    active = active == PtzDirection.RIGHT,
                    onPtz = onPtz,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(8.dp),
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.align(Alignment.Center).size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Sensors,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Удерживайте стрелку для поворота",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PtzDirectionKey(
    icon: ImageVector,
    direction: PtzDirection,
    active: Boolean,
    onPtz: (PtzDirection, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Surface(
        shape = CircleShape,
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .size(46.dp)
            .pointerInput(direction) {
                detectTapGestures(
                    onPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onPtz(direction, true)
                        try {
                            tryAwaitRelease()
                        } finally {
                            onPtz(direction, false)
                        }
                    },
                )
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = direction.name, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
private fun NodeSeekBar(
    start: Long,
    positionMs: Long,
    durationMs: Long,
    isPaused: Boolean,
    playbackSpeed: Float,
    automaticSpeed: Boolean,
    isPinned: Boolean,
    hasNextArchive: Boolean,
    onTogglePlayPause: () -> Unit,
    onCycleSpeed: () -> Unit,
    timeline: ArchiveTimeline,
    onSeekTime: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onPlayNext: () -> Unit,
    onTogglePin: () -> Unit,
    onDownload: () -> Unit,
) {
    val safeDuration = durationMs.coerceAtLeast(1L)
    var draggingValue by remember { mutableStateOf<Float?>(null) }
    val sliderFraction = draggingValue ?: (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val shownPosMs = draggingValue?.let { (it * safeDuration).toLong() } ?: positionMs
    val speedLabel = when {
        automaticSpeed -> "Авто"
        playbackSpeed >= 3.5f -> "4×"
        playbackSpeed >= 1.5f -> "2×"
        else -> "1×"
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            val hasTimeline = start > 0 && timeline.clips.isNotEmpty()
            if (hasTimeline) {
                TimeRuler(timeline, start + positionMs, onSeekTime)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatPlaybackMs(shownPosMs),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = sliderFraction,
                        onValueChange = { draggingValue = it },
                        onValueChangeFinished = {
                            val target = draggingValue?.let { (it * safeDuration).toLong() }
                            draggingValue = null
                            if (target != null) onSeekTo(target)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                    )
                    Text(
                        text = formatPlaybackMs(safeDuration),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                TextButton(onClick = onCycleSpeed, contentPadding = PaddingValues(0.dp), modifier = Modifier.width(40.dp)) {
                    Text(speedLabel, style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = {
                    if (hasTimeline) onSeekTime(start + positionMs - 10_000)
                    else onSeekTo((positionMs - 10_000L).coerceAtLeast(0L))
                }) {
                    Icon(Icons.Rounded.Replay10, "Назад на 10 секунд")
                }
                IconButton(shapes = IconButtonDefaults.shapes(), onClick = onTogglePlayPause) {
                    Icon(
                        imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = if (isPaused) "Воспроизвести" else "Пауза",
                    )
                }
                IconButton(onClick = {
                    if (hasTimeline) onSeekTime(start + positionMs + 10_000)
                    else onSeekTo((positionMs + 10_000L).coerceAtMost(safeDuration))
                }) {
                    Icon(Icons.Rounded.Forward10, "Вперёд на 10 секунд")
                }
                if (hasNextArchive) {
                    IconButton(onClick = onPlayNext) {
                        Icon(Icons.Rounded.SkipNext, "Следующая запись")
                    }
                }
                IconButton(shapes = IconButtonDefaults.shapes(), onClick = onTogglePin) {
                    Icon(
                        imageVector = if (isPinned) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                        contentDescription = if (isPinned) "Открепить" else "Закрепить",
                        tint = if (isPinned) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                IconButton(shapes = IconButtonDefaults.shapes(), onClick = onDownload) {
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

private fun formatPlaybackMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}

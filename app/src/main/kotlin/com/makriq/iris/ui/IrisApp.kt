package com.makriq.iris.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.AppContainer
import com.makriq.iris.data.CameraOrder
import com.makriq.iris.data.UpdateState
import com.makriq.iris.ui.screens.EventsScreen
import com.makriq.iris.ui.screens.HomeScreen
import com.makriq.iris.ui.screens.LiveScreen
import com.makriq.iris.ui.screens.LoginScreen
import com.makriq.iris.ui.screens.SettingsScreen
import com.makriq.iris.ui.theme.IrisTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

@Serializable
private data object MainTabsDest

@Serializable
private data class LiveDest(
    val serial: String,
    val recordingId: String? = null,
    val seekMs: Long = 0L,
    val openArchive: Boolean = false,
)

private data class TopTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

@Composable
fun IrisApp(
    container: AppContainer,
    versionName: String,
    incomingNodeUri: String? = null,
    onConsumeIncomingNodeUri: () -> Unit = {},
    incomingCameraLaunch: PendingCameraLaunch? = null,
    onConsumeIncomingCameraLaunch: () -> Unit = {},
) {
    val appVm: AppViewModel = viewModel(factory = AppViewModel.factory(container))
    val account by appVm.account.collectAsStateWithLifecycle()
    val theme by appVm.theme.collectAsStateWithLifecycle()
    val dynamicColor by appVm.dynamicColor.collectAsStateWithLifecycle()
    val notice by appVm.notice.collectAsStateWithLifecycle()
    val regionId by appVm.regionId.collectAsStateWithLifecycle()
    val pendingNodeUri by appVm.pendingNodeUri.collectAsStateWithLifecycle()

    LaunchedEffect(incomingNodeUri) {
        if (!incomingNodeUri.isNullOrBlank()) {
            appVm.onDeepLinkUri(incomingNodeUri)
            onConsumeIncomingNodeUri()
        }
    }

    LaunchedEffect(incomingCameraLaunch) {
        if (incomingCameraLaunch != null) {
            appVm.onCameraNotificationLaunch(
                incomingCameraLaunch.serial,
                incomingCameraLaunch.recordingId,
                incomingCameraLaunch.seekMs,
            )
            onConsumeIncomingCameraLaunch()
        }
    }

    IrisTheme(themeMode = theme, dynamicColor = dynamicColor) {
        when (val state = account) {
            AccountState.Restoring -> {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ContainedLoadingIndicator()
                    }
                }
            }

            AccountState.SignedOut -> {
                LoginScreen(
                    initialRegionId = regionId,
                    notice = notice,
                    pendingNodeUri = pendingNodeUri,
                    onConsumePendingNodeUri = appVm::consumePendingNodeUri,
                    onSignIn = { login, password, region, remember ->
                        appVm.signIn(login, password, region, remember)
                    },
                    onSignInNode = { baseUrl, token, tlsPin ->
                        appVm.signInNode(baseUrl, token, tlsPin)
                    },
                )
            }

            is AccountState.SignedIn -> {
                SignedInShell(
                    appVm = appVm,
                    container = container,
                    loginLabel = state.login,
                    devices = state.devices,
                    refreshing = state.refreshing,
                    icseeState = state,
                    nodeState = null,
                    versionName = versionName,
                )
            }

            is AccountState.NodeSignedIn -> {
                val hostLabel = state.connection.baseUrl
                    .removePrefix("https://")
                    .removePrefix("http://")
                SignedInShell(
                    appVm = appVm,
                    container = container,
                    loginLabel = state.info.tokenName.ifBlank { hostLabel },
                    devices = state.devices,
                    refreshing = state.refreshing,
                    icseeState = null,
                    nodeState = state,
                    versionName = versionName,
                )
            }
        }
    }
}

@Composable
private fun SignedInShell(
    appVm: AppViewModel,
    container: AppContainer,
    loginLabel: String,
    devices: List<com.makriq.iris.protocol.ams.CameraDevice>,
    refreshing: Boolean,
    icseeState: AccountState.SignedIn?,
    nodeState: AccountState.NodeSignedIn?,
    versionName: String,
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentDest = backStack?.destination
    val eventsVm: EventsViewModel = viewModel(factory = EventsViewModel.factory(container))
    val scope = rememberCoroutineScope()
    val pendingCameraLaunch by appVm.pendingCameraLaunch.collectAsStateWithLifecycle()

    LaunchedEffect(pendingCameraLaunch, devices) {
        val target = pendingCameraLaunch ?: return@LaunchedEffect
        if (devices.any { it.serial == target.serial }) {
            appVm.consumePendingCameraLaunch()
            navController.navigate(
                LiveDest(
                    serial = target.serial,
                    recordingId = target.recordingId,
                    seekMs = target.seekMs,
                ),
            )
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                appVm.onAppResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val tabs = remember {
        listOf(
            TopTab("Камеры", Icons.Rounded.Videocam, Icons.Outlined.Videocam),
            TopTab("События", Icons.Rounded.Notifications, Icons.Outlined.Notifications),
            TopTab("Настройки", Icons.Rounded.Settings, Icons.Outlined.Settings),
        )
    }

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })
    val isOnMainTabs = currentDest == null || currentDest.hasRoute<MainTabsDest>()
    val navInsetsBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val floatingBarClearance = PaddingValues(bottom = navInsetsBottom + 94.dp)

    val spatialIntSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val spatialFloatSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

    fun scrollToTab(index: Int) {
        scope.launch {
            pagerState.animateScrollToPage(
                page = index,
                animationSpec = spatialFloatSpec,
            )
        }
    }

    // Pressing Back on Events or Settings smoothly glides back to Cameras first.
    BackHandler(enabled = isOnMainTabs && pagerState.currentPage != 0) {
        scrollToTab(0)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        NavHost(
            navController = navController,
            startDestination = MainTabsDest,
            enterTransition = { fadeIn(effectsSpec) + scaleIn(spatialFloatSpec, initialScale = 0.94f) },
            exitTransition = { fadeOut(effectsSpec) + scaleOut(spatialFloatSpec, targetScale = 0.96f) },
            popEnterTransition = { fadeIn(effectsSpec) + scaleIn(spatialFloatSpec, initialScale = 0.96f) },
            popExitTransition = { fadeOut(effectsSpec) + scaleOut(spatialFloatSpec, targetScale = 0.94f) },
            modifier = Modifier.fillMaxSize(),
        ) {
            composable<MainTabsDest> {
                val statuses by appVm.cameraStatuses.collectAsStateWithLifecycle()
                val thumbVersions by appVm.thumbVersions.collectAsStateWithLifecycle()
                val eventsState by eventsVm.uiState.collectAsStateWithLifecycle()
                val hasStoredPassword by appVm.hasStoredPassword.collectAsStateWithLifecycle()
                val theme by appVm.theme.collectAsStateWithLifecycle()
                val dynamicColor by appVm.dynamicColor.collectAsStateWithLifecycle()
                val quality by appVm.quality.collectAsStateWithLifecycle()
                val notificationsEnabled by appVm.notificationsEnabled.collectAsStateWithLifecycle()
                val notificationsInstant by appVm.notificationsInstant.collectAsStateWithLifecycle()
                val notificationKinds by appVm.notificationKinds.collectAsStateWithLifecycle()
                val updateState by appVm.updateState.collectAsStateWithLifecycle()
                val hasGitHubToken by appVm.hasGitHubToken.collectAsStateWithLifecycle()
                val cameraOrder by appVm.cameraOrder.collectAsStateWithLifecycle()
                val orderedDevices = remember(devices, cameraOrder) {
                    CameraOrder.apply(devices, cameraOrder)
                }
                var isDraggingCamera by remember { mutableStateOf(false) }

                LaunchedEffect(orderedDevices.size, pagerState.currentPage) {
                    if (orderedDevices.size <= 1 || pagerState.currentPage != 0) {
                        isDraggingCamera = false
                    }
                }

                // Lazily fetch events the first time the user visits or swipes into Events.
                LaunchedEffect(pagerState.settledPage, orderedDevices) {
                    if (pagerState.settledPage == 1) {
                        eventsVm.ensureInitialized(orderedDevices.firstOrNull()?.serial)
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    userScrollEnabled = !isDraggingCamera,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    when (page) {
                        0 -> HomeScreen(
                            login = loginLabel,
                            devices = orderedDevices,
                            statuses = statuses,
                            thumbVersions = thumbVersions,
                            recording = nodeState?.nodeCameras?.filterValues { it.recordingActive }?.keys.orEmpty(),
                            snapshots = container.snapshots,
                            refreshing = refreshing,
                            onDraggingChange = { isDraggingCamera = it },
                            onReorderCameras = appVm::setCameraOrder,
                            onOpenCamera = { device ->
                                navController.navigate(LiveDest(serial = device.serial))
                            },
                            onEvents = { device ->
                                eventsVm.selectFilter(null)
                                eventsVm.selectCamera(device.serial)
                                scrollToTab(1)
                            },
                            onArchive = { device ->
                                navController.navigate(LiveDest(serial = device.serial, openArchive = true))
                            },
                            onRefresh = appVm::refreshDevicesAndStatuses,
                            onOpenSettings = { scrollToTab(2) },
                            bottomBarPadding = floatingBarClearance,
                        )

                        1 -> EventsScreen(
                            devices = orderedDevices,
                            state = eventsState,
                            onSelectCamera = eventsVm::selectCamera,
                            onSelectFilter = eventsVm::selectFilter,
                            onRefresh = eventsVm::refresh,
                            onSaveBitmap = eventsVm::saveEventBitmap,
                            onOpenEventVideo = { serial, recordingId, seekMs ->
                                navController.navigate(
                                    LiveDest(
                                        serial = serial,
                                        recordingId = recordingId,
                                        seekMs = seekMs,
                                    ),
                                )
                            },
                            bottomBarPadding = floatingBarClearance,
                        )

                        else -> SettingsScreen(
                            login = loginLabel,
                            session = icseeState?.session,
                            nodeState = nodeState,
                            hasStoredPassword = hasStoredPassword,
                            theme = theme,
                            dynamicColor = dynamicColor,
                            quality = quality,
                            notificationsEnabled = notificationsEnabled,
                            notificationsInstant = notificationsInstant,
                            notificationKinds = notificationKinds,
                            version = versionName,
                            updateState = updateState,
                            hasGitHubToken = hasGitHubToken,
                            onTheme = appVm::setTheme,
                            onDynamicColor = appVm::setDynamicColor,
                            onQuality = appVm::setQuality,
                            onNotificationsEnabled = appVm::setNotificationsEnabled,
                            onNotificationsInstant = appVm::setNotificationsInstant,
                            onToggleNotificationKind = appVm::toggleNotificationKind,
                            onCheckUpdates = appVm::checkForUpdates,
                            onDownloadUpdate = appVm::downloadUpdate,
                            onInstallUpdate = appVm::installDownloadedUpdate,
                            onSaveGitHubToken = appVm::setGitHubToken,
                            onForgetPassword = appVm::forgetPassword,
                            onSignOut = appVm::signOut,
                            bottomBarPadding = floatingBarClearance,
                        )
                    }
                }
            }

            composable<LiveDest> { entry ->
                val dest = entry.toRoute<LiveDest>()
                val context = LocalContext.current
                val liveVm: LiveViewModel = viewModel(
                    viewModelStoreOwner = entry,
                    factory = LiveViewModel.factory(
                        context = context,
                        container = container,
                        serial = dest.serial,
                        initialRecordingId = dest.recordingId,
                        initialSeekMs = dest.seekMs,
                    ),
                )
                val device = liveVm.device
                if (device == null) {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                    return@composable
                }

                LaunchedEffect(liveVm) {
                    if (dest.openArchive) liveVm.openArchive()
                }
                val liveLifecycle = LocalLifecycleOwner.current
                DisposableEffect(liveLifecycle, liveVm) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_STOP -> liveVm.onBackground()
                            Lifecycle.Event.ON_START -> liveVm.onForeground()
                            else -> Unit
                        }
                    }
                    liveLifecycle.lifecycle.addObserver(observer)
                    onDispose { liveLifecycle.lifecycle.removeObserver(observer) }
                }

                val recentVm: EventsViewModel = viewModel(
                    viewModelStoreOwner = entry,
                    factory = EventsViewModel.factory(container),
                )
                val recent by recentVm.uiState.collectAsStateWithLifecycle()
                LaunchedEffect(recentVm) { recentVm.selectCamera(device.serial) }
                val playback by liveVm.playbackState.collectAsStateWithLifecycle()
                val archive by liveVm.archiveState.collectAsStateWithLifecycle()

                LiveScreen(
                    device = device,
                    isNodeMode = liveVm.isNodeMode,
                    state = playback,
                    archiveState = archive,
                    recent = recent,
                    onRefreshEvents = recentVm::refresh,
                    onPlayEvent = liveVm::playEvent,
                    onSaveEvent = recentVm::saveEventBitmap,
                    onBack = { navController.popBackStack() },
                    onAttachSurface = liveVm::attachSurface,
                    onQuality = liveVm::setQuality,
                    onToggleAudio = liveVm::toggleAudio,
                    onTogglePlayPause = liveVm::togglePlayPause,
                    onCycleSpeed = liveVm::cyclePlaybackSpeed,
                    onSeekTo = liveVm::seekTo,
                    onPlayNextArchive = { liveVm.playNextArchive() },
                    onClearInfoMessage = liveVm::clearInfoMessage,
                    onSaveSnapshot = liveVm::saveSnapshot,
                    onSaveNodeRecording = liveVm::saveNodeRecording,
                    onSaveCurrentNodeRecording = liveVm::saveCurrentNodeRecording,
                    onToggleArchivePin = liveVm::togglePinRecording,
                    onToggleCurrentPin = liveVm::toggleCurrentRecordingPinned,
                    onUpdateThumbnail = liveVm::updatePreviewThumbnail,
                    onPtz = liveVm::ptz,
                    onRetry = liveVm::retry,
                    onReturnToLive = liveVm::returnToLive,
                    onOpenArchive = liveVm::openArchive,
                    onCloseArchive = liveVm::closeArchive,
                    onSelectArchiveDay = liveVm::selectArchiveDay,
                    onSetArchivePinnedOnly = liveVm::setPinnedOnly,
                    onPlayArchive = liveVm::playArchive,
                )
            }
        }

        // Expressive floating navigation island tracking the HorizontalPager live 1:1!
        val liveSliderPosition = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
            .coerceIn(0f, (tabs.size - 1).toFloat())

        AnimatedVisibility(
            visible = isOnMainTabs,
            enter = fadeIn(effectsSpec) + slideInVertically(spatialIntSpec) { it / 2 },
            exit = fadeOut(effectsSpec) + slideOutVertically(spatialIntSpec) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            IrisFloatingNavIsland(
                tabs = tabs,
                sliderPosition = liveSliderPosition,
                activeIndex = liveSliderPosition.roundToInt().coerceIn(0, tabs.lastIndex),
                onSelect = { index -> scrollToTab(index) },
            )
        }
        val activeUpdate by appVm.updateState.collectAsStateWithLifecycle()
        val availableUpdate = activeUpdate as? UpdateState.Available
        if (availableUpdate != null && isOnMainTabs) {
            AlertDialog(
                onDismissRequest = appVm::dismissUpdatePrompt,
                title = { Text("Доступно обновление ${availableUpdate.release.tag}") },
                text = {
                    val notes = availableUpdate.release.notes
                    Text(
                        if (notes.isNotBlank()) notes.take(400)
                        else "Новая версия Iris готова к скачиванию и установке с GitHub Releases.",
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            scrollToTab(2)
                            appVm.downloadUpdate(availableUpdate.release)
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("Обновить")
                    }
                },
                dismissButton = {
                    TextButton(onClick = appVm::dismissUpdatePrompt) {
                        Text("Позже")
                    }
                },
            )
        }
    }
}

/**
 * Floating M3 Expressive navigation capsule with a live sliding pill synchronized
 * 1:1 with HorizontalPager swipe gestures and spring tab switches.
 */
@Composable
private fun IrisFloatingNavIsland(
    tabs: List<TopTab>,
    sliderPosition: Float,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Subtle kinetic stretch while the pill glides between slots (0 at rest, peaks mid-swipe).
    val frac = abs(sliderPosition - sliderPosition.roundToInt()).coerceIn(0f, 0.5f) * 2f
    val stretchScaleX = 1f + frac * 0.08f
    val stretchScaleY = 1f - frac * 0.04f

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(68.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
        ) {
            val density = LocalDensity.current
            val slotWidth = maxWidth / tabs.size
            val slotWidthPx = with(density) { slotWidth.toPx() }

            // Live-tracked sliding pill behind the tabs
            Box(
                modifier = Modifier
                    .offset { IntOffset((sliderPosition * slotWidthPx).roundToInt(), 0) }
                    .width(slotWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = stretchScaleX
                        scaleY = stretchScaleY
                    }
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )

            Row(modifier = Modifier.fillMaxSize()) {
                tabs.forEachIndexed { index, tab ->
                    val selected = index == activeIndex
                    val contentColor by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                        label = "tabColor$index",
                    )
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1.08f else 0.96f,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "tabIconScale$index",
                    )
                    val interaction = remember { MutableInteractionSource() }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = interaction,
                                indication = ripple(bounded = true),
                                role = Role.Tab,
                                onClick = { onSelect(index) },
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                            contentDescription = tab.label,
                            tint = contentColor,
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                },
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

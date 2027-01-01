package com.makriq.iris.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.History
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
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
import com.makriq.iris.ui.screens.HistorySection
import com.makriq.iris.ui.screens.HomeScreen
import com.makriq.iris.ui.screens.LiveScreen
import com.makriq.iris.ui.screens.LoginScreen
import com.makriq.iris.ui.screens.SettingsScreen
import com.makriq.iris.ui.theme.IrisTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import com.makriq.iris.media.atTime
import kotlinx.serialization.Serializable

@Serializable
private data object MainTabsDest

@Serializable
private data class LiveDest(
    val serial: String,
    val recordingId: String? = null,
    val seekMs: Long = 0L,
    val archiveToken: Long = 0L,
    val eventTime: Long = 0L,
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
                incomingCameraLaunch.eventTime,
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
    val archiveVm: ArchiveViewModel = viewModel(factory = ArchiveViewModel.factory(container))
    var historySection by rememberSaveable { mutableStateOf(HistorySection.EVENTS) }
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
                    eventTime = target.eventTime,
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
            TopTab("История", Icons.Rounded.History, Icons.Outlined.History),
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
                val archiveState by archiveVm.uiState.collectAsStateWithLifecycle()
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

                // Lazily fetch events or archive the first time the user visits or swipes into History.
                LaunchedEffect(pagerState.settledPage, historySection, orderedDevices) {
                    if (pagerState.settledPage == 1) {
                        when (historySection) {
                            HistorySection.EVENTS -> eventsVm.ensureInitialized(orderedDevices.firstOrNull()?.serial)
                            HistorySection.ARCHIVE -> archiveVm.ensureInitialized(
                                eventsState.selectedSerial ?: orderedDevices.firstOrNull()?.serial,
                            )
                        }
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
                                historySection = HistorySection.EVENTS
                                eventsVm.selectFilter(null)
                                eventsVm.selectCamera(device.serial)
                                scrollToTab(1)
                            },
                            onArchive = { device ->
                                historySection = HistorySection.ARCHIVE
                                archiveVm.selectCamera(device.serial)
                                scrollToTab(1)
                            },
                            onRefresh = appVm::refreshDevicesAndStatuses,
                            onOpenSettings = { scrollToTab(2) },
                            bottomBarPadding = floatingBarClearance,
                        )

                        1 -> EventsScreen(
                            devices = orderedDevices,
                            state = eventsState,
                            section = historySection,
                            onSelectSection = { next ->
                                historySection = next
                                when (next) {
                                    HistorySection.EVENTS ->
                                        eventsVm.ensureInitialized(orderedDevices.firstOrNull()?.serial)
                                    HistorySection.ARCHIVE -> {
                                        val preferred = eventsState.selectedSerial
                                        if (preferred != null) {
                                            archiveVm.selectCamera(preferred)
                                        } else {
                                            archiveVm.ensureInitialized(orderedDevices.firstOrNull()?.serial)
                                        }
                                    }
                                }
                            },
                            archiveState = archiveState,
                            onSelectCamera = eventsVm::selectCamera,
                            onSelectFilter = eventsVm::selectFilter,
                            onRefresh = eventsVm::refresh,
                            onSaveBitmap = eventsVm::saveEventBitmap,
                            onOpenEventVideo = { serial, recordingId, seekMs, eventTime ->
                                navController.navigate(
                                    LiveDest(
                                        serial = serial,
                                        recordingId = recordingId,
                                        seekMs = seekMs,
                                        eventTime = eventTime,
                                    ),
                                )
                            },
                            onSelectArchiveCamera = archiveVm::selectCamera,
                            onSelectArchiveDay = archiveVm::selectDay,
                            onSetArchivePinnedOnly = archiveVm::setPinnedOnly,
                            onRefreshArchive = archiveVm::refresh,
                            onToggleArchivePin = archiveVm::togglePinRecording,
                            onSaveArchiveRecording = archiveVm::saveNodeRecording,
                            onOpenArchiveRecording = { serial, item, playlist, offset ->
                                val token = container.stageArchivePlayback(
                                    serial = serial,
                                    item = item,
                                    playlist = playlist,
                                    seekMs = offset,
                                )
                                navController.navigate(
                                    LiveDest(
                                        serial = serial,
                                        recordingId = item.nodeRecordingId,
                                        seekMs = offset,
                                        archiveToken = token,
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
                        archiveToken = dest.archiveToken,
                        eventTime = dest.eventTime,
                    ),
                )
                val device = liveVm.device
                if (device == null) {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                    return@composable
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

                val playback by liveVm.playbackState.collectAsStateWithLifecycle()

                val timeline by liveVm.timeline.collectAsStateWithLifecycle()
                LiveScreen(
                    device = device,
                    cameras = devices,
                    onSwitchCamera = switch@{ serial, time ->
                        val node = container.account.currentNodeClient ?: return@switch false
                        val rows = runCatching { node.recordingWindow(serial, time - 3_600_000, time) }
                            .getOrNull() ?: return@switch false
                        val item = rows.map { it.toArchiveItem() }.sortedBy { it.startEpochMs }.atTime(time)
                            ?: return@switch false
                        val offset = time - item.startEpochMs
                        val token = container.stageArchivePlayback(serial, item, listOf(item), offset)
                        navController.navigate(LiveDest(serial, item.nodeRecordingId, offset, token)) {
                            popUpTo<LiveDest> { inclusive = true }
                        }
                        true
                    },
                    isNodeMode = liveVm.isNodeMode,
                    state = playback,
                    timeline = timeline,
                    onSeekTime = liveVm::seekTime,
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
                    onSaveCurrentNodeRecording = liveVm::saveCurrentNodeRecording,
                    onToggleCurrentPin = {
                        liveVm.toggleCurrentRecordingPinned()?.let { (id, confirmed) ->
                            archiveVm.syncPinnedState(id, confirmed)
                            confirmed
                        }
                    },
                    onUpdateThumbnail = liveVm::updatePreviewThumbnail,
                    onPtz = liveVm::ptz,
                    onRetry = liveVm::retry,
                    onReturnToLive = liveVm::returnToLive,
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

/** The selected destination expands continuously as the pager moves. */
@Composable
private fun IrisFloatingNavIsland(
    tabs: List<TopTab>,
    sliderPosition: Float,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.widthIn(max = 296.dp).fillMaxWidth(),
        shape = CircleShape,
        color = colors.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.selectableGroup().padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEachIndexed { index, tab ->
                val selected = index == activeIndex
                val progress = (1f - abs(sliderPosition - index)).coerceIn(0f, 1f)
                val labelFraction = ((progress - 0.35f) / 0.65f).coerceIn(0f, 1f)
                val tint = lerp(colors.onSurfaceVariant, colors.onPrimaryContainer, progress)
                Row(
                    modifier = Modifier
                        .weight(1f + 1.4f * progress)
                        .height(48.dp)
                        .clip(CircleShape)
                        .background(lerp(colors.surfaceContainerHigh, colors.primaryContainer, progress))
                        .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(index) })
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                        contentDescription = if (selected) null else tab.label,
                        tint = tint,
                        modifier = Modifier.size(24.dp),
                    )
                    if (labelFraction > 0f) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clipToBounds()
                                .layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    val width = (placeable.width * labelFraction).roundToInt()
                                    layout(width, placeable.height) {
                                        placeable.placeRelative(0, 0)
                                    }
                                }
                                .graphicsLayer { alpha = labelFraction },
                        ) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                tab.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

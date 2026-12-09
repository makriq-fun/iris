package com.makriq.iris.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.AppContainer
import com.makriq.iris.ui.screens.EventsScreen
import com.makriq.iris.ui.screens.HomeScreen
import com.makriq.iris.ui.screens.LiveScreen
import com.makriq.iris.ui.screens.LoginScreen
import com.makriq.iris.ui.screens.SettingsScreen
import com.makriq.iris.ui.theme.IrisTheme
import kotlinx.serialization.Serializable

@Serializable
private data object HomeDest

@Serializable
private data object EventsDest

@Serializable
private data object SettingsDest

@Serializable
private data class LiveDest(val serial: String)

private data class TopTab(
    val route: Any,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

@Composable
fun IrisApp(
    container: AppContainer,
    versionName: String,
) {
    val appVm: AppViewModel = viewModel(factory = AppViewModel.factory(container))
    val account by appVm.account.collectAsStateWithLifecycle()
    val theme by appVm.theme.collectAsStateWithLifecycle()
    val dynamicColor by appVm.dynamicColor.collectAsStateWithLifecycle()
    val notice by appVm.notice.collectAsStateWithLifecycle()
    val regionId by appVm.regionId.collectAsStateWithLifecycle()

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
                    onSignIn = { login, password, region, remember ->
                        appVm.signIn(login, password, region, remember)
                    },
                )
            }

            is AccountState.SignedIn -> {
                SignedInShell(
                    appVm = appVm,
                    container = container,
                    accountState = state,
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
    accountState: AccountState.SignedIn,
    versionName: String,
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentDest = backStack?.destination

    val eventsVm: EventsViewModel = viewModel(factory = EventsViewModel.factory(container))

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

    val tabs = listOf(
        TopTab(HomeDest, "Камеры", Icons.Rounded.Videocam, Icons.Outlined.Videocam),
        TopTab(EventsDest, "События", Icons.Rounded.Notifications, Icons.Outlined.Notifications),
        TopTab(SettingsDest, "Настройки", Icons.Rounded.Settings, Icons.Outlined.Settings),
    )

    val showBottomBar = currentDest != null && !currentDest.hasRoute<LiveDest>()

    fun navigateToTab(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBottomBar) {
                ShortNavigationBar {
                    tabs.forEach { tab ->
                        val selected = currentDest.hasRoute(tab.route::class)
                        ShortNavigationBarItem(
                            selected = selected,
                            onClick = { if (!selected) navigateToTab(tab.route) },
                            icon = {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label,
                                )
                            },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { scaffoldPadding ->
        NavHost(
            navController = navController,
            startDestination = HomeDest,
            enterTransition = { fadeIn(tween(200)) },
            exitTransition = { fadeOut(tween(150)) },
            modifier = Modifier.fillMaxSize(),
        ) {
            composable<HomeDest> {
                val statuses by appVm.cameraStatuses.collectAsStateWithLifecycle()
                val thumbVersions by appVm.thumbVersions.collectAsStateWithLifecycle()
                HomeScreen(
                    login = accountState.login,
                    devices = accountState.devices,
                    statuses = statuses,
                    thumbVersions = thumbVersions,
                    snapshots = container.snapshots,
                    refreshing = accountState.refreshing,
                    onOpenCamera = { device ->
                        navController.navigate(LiveDest(serial = device.serial))
                    },
                    onRefresh = appVm::refreshDevicesAndStatuses,
                    onOpenSettings = { navigateToTab(SettingsDest) },
                    bottomBarPadding = scaffoldPadding,
                )
            }

            composable<EventsDest> {
                val eventsState by eventsVm.uiState.collectAsStateWithLifecycle()
                LaunchedEffect(accountState.devices) {
                    eventsVm.ensureInitialized(accountState.devices.firstOrNull()?.serial)
                }
                EventsScreen(
                    devices = accountState.devices,
                    state = eventsState,
                    onSelectCamera = eventsVm::selectCamera,
                    onSelectFilter = eventsVm::selectFilter,
                    onRefresh = eventsVm::refresh,
                    onSaveBitmap = eventsVm::saveEventBitmap,
                    bottomBarPadding = scaffoldPadding,
                )
            }

            composable<SettingsDest> {
                val hasStoredPassword by appVm.hasStoredPassword.collectAsStateWithLifecycle()
                val theme by appVm.theme.collectAsStateWithLifecycle()
                val dynamicColor by appVm.dynamicColor.collectAsStateWithLifecycle()
                val quality by appVm.quality.collectAsStateWithLifecycle()
                SettingsScreen(
                    login = accountState.login,
                    session = accountState.session,
                    hasStoredPassword = hasStoredPassword,
                    theme = theme,
                    dynamicColor = dynamicColor,
                    quality = quality,
                    version = versionName,
                    onTheme = appVm::setTheme,
                    onDynamicColor = appVm::setDynamicColor,
                    onQuality = appVm::setQuality,
                    onForgetPassword = appVm::forgetPassword,
                    onSignOut = appVm::signOut,
                    bottomBarPadding = scaffoldPadding,
                )
            }

            composable<LiveDest> { entry ->
                val dest = entry.toRoute<LiveDest>()
                val context = LocalContext.current
                val liveVm: LiveViewModel = viewModel(
                    viewModelStoreOwner = entry,
                    factory = LiveViewModel.factory(context, container, dest.serial),
                )
                val device = liveVm.device
                if (device == null) {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                    return@composable
                }

                // Pause streaming when the app goes to background; resume on foreground!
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
                val archive by liveVm.archiveState.collectAsStateWithLifecycle()

                LiveScreen(
                    device = device,
                    state = playback,
                    archiveState = archive,
                    onBack = { navController.popBackStack() },
                    onAttachSurface = liveVm::attachSurface,
                    onQuality = liveVm::setQuality,
                    onToggleAudio = liveVm::toggleAudio,
                    onSaveSnapshot = liveVm::saveSnapshot,
                    onUpdateThumbnail = liveVm::updatePreviewThumbnail,
                    onPtz = liveVm::ptz,
                    onRetry = liveVm::retry,
                    onReturnToLive = liveVm::returnToLive,
                    onOpenArchive = liveVm::openArchive,
                    onCloseArchive = liveVm::closeArchive,
                    onSelectArchiveDay = liveVm::selectArchiveDay,
                    onPlayRecording = liveVm::playRecording,
                )
            }
        }
    }
}

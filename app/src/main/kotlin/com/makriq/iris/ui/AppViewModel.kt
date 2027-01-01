package com.makriq.iris.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.AppContainer
import com.makriq.iris.data.CameraReachability
import com.makriq.iris.data.ReleaseInfo
import com.makriq.iris.data.SignInResult
import com.makriq.iris.data.ThemeMode
import com.makriq.iris.data.UpdateState
import com.makriq.iris.notifications.EventNotificationManager
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.node.NodeConnectionUri
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class PendingCameraLaunch(
    val serial: String,
    val recordingId: String? = null,
    val seekMs: Long = 0L,
    val eventTime: Long = 0L,
)

class AppViewModel(val container: AppContainer) : ViewModel() {

    val account: StateFlow<AccountState> = container.account.state
    val hasStoredPassword: StateFlow<Boolean> = container.account.hasStoredPassword
    val notice: StateFlow<String?> = container.account.notice
    val cameraStatuses: StateFlow<Map<String, CameraReachability>> = container.cameraStatus.statuses
    val thumbVersions: StateFlow<Map<String, Long>> = container.snapshots.thumbVersions

    val theme: StateFlow<ThemeMode> = container.settings.theme
    val dynamicColor: StateFlow<Boolean> = container.settings.dynamicColor
    val quality: StateFlow<StreamQuality> = container.settings.quality
    val regionId: StateFlow<String> = container.settings.regionId
    val cameraOrder: StateFlow<List<String>> = container.settings.cameraOrder

    val updateState: StateFlow<UpdateState> = container.updater.state
    val hasGitHubToken: StateFlow<Boolean> = container.updater.hasToken

    val notificationsEnabled: StateFlow<Boolean> = container.settings.notificationsEnabled
    val notificationsInstant: StateFlow<Boolean> = container.settings.notificationsInstant
    val notificationKinds: StateFlow<Set<EventKind>> = container.settings.notificationKinds

    private val _pendingNodeUri = MutableStateFlow<NodeConnectionUri?>(null)
    val pendingNodeUri: StateFlow<NodeConnectionUri?> = _pendingNodeUri.asStateFlow()

    private val _pendingCameraLaunch = MutableStateFlow<PendingCameraLaunch?>(null)
    val pendingCameraLaunch: StateFlow<PendingCameraLaunch?> = _pendingCameraLaunch.asStateFlow()

    private var updateJob: Job? = null

    init {
        viewModelScope.launch {
            container.updater.init()
            container.account.restore()
            syncStatusesAndPreviews()
            EventNotificationManager.syncBackgroundMonitoring(container.appContext, container)
            launch { container.updater.checkIfDue() }
        }
    }

    suspend fun signIn(
        login: String,
        password: String,
        regionId: String,
        rememberPassword: Boolean,
    ): SignInResult {
        val result = container.account.signIn(login, password, regionId, rememberPassword)
        if (result is SignInResult.Success) {
            container.settings.setRegionId(regionId)
            EventNotificationManager.syncBackgroundMonitoring(container.appContext, container)
            viewModelScope.launch { syncStatusesAndPreviews() }
        }
        return result
    }

    suspend fun signInNode(
        baseUrl: String,
        token: String,
        tlsPin: String?,
    ): SignInResult {
        val result = container.account.signInNode(baseUrl, token, tlsPin)
        if (result is SignInResult.Success) {
            _pendingNodeUri.value = null
            EventNotificationManager.syncBackgroundMonitoring(container.appContext, container)
            viewModelScope.launch { syncStatusesAndPreviews() }
        }
        return result
    }

    fun onAppResumed() {
        container.updater.resumePendingInstallIfPermitted()
        viewModelScope.launch {
            container.account.refreshIfNeeded()
            syncStatusesAndPreviews()
        }
    }

    fun refreshDevicesAndStatuses() {
        viewModelScope.launch {
            container.account.refreshDevices()
            syncStatusesAndPreviews()
        }
    }

    private suspend fun syncStatusesAndPreviews() {
        when (val st = container.account.state.value) {
            is AccountState.SignedIn -> {
                if (st.devices.isNotEmpty()) {
                    container.cameraStatus.refreshAll(st.devices)
                }
            }
            is AccountState.NodeSignedIn -> {
                container.cameraStatus.applyNodeStatuses(
                    st.nodeCameras.mapValues { it.value.online },
                )
                val node = container.account.currentNodeClient ?: return
                for (cam in st.nodeCameras.values) {
                    if (cam.hasPreview) {
                        viewModelScope.launch {
                            node.downloadPreviewBytes(cam.serial)?.let { bytes ->
                                container.snapshots.savePreviewThumbnailBytes(cam.serial, bytes)
                            }
                        }
                    }
                }
            }
            else -> Unit
        }
    }

    fun checkForUpdates() {
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            container.updater.checkForUpdates(silent = false)
        }
    }

    fun downloadUpdate(release: ReleaseInfo) {
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            container.updater.downloadAndInstall(release)
        }
    }

    fun installDownloadedUpdate(release: ReleaseInfo, apkFile: File) {
        container.updater.launchInstaller(release, apkFile)
    }

    fun setGitHubToken(token: String?) {
        viewModelScope.launch {
            container.updater.setGitHubToken(token)
            if (!token.isNullOrBlank()) {
                container.updater.checkForUpdates(silent = false)
            }
        }
    }

    fun dismissUpdatePrompt() = container.updater.dismissBanner()

    fun forgetPassword() {
        viewModelScope.launch { container.account.forgetPassword() }
    }

    fun signOut() {
        viewModelScope.launch {
            container.account.signOut()
            EventNotificationManager.syncBackgroundMonitoring(container.appContext, container)
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        container.settings.setNotificationsEnabled(enabled)
        EventNotificationManager.syncBackgroundMonitoring(container.appContext, container)
    }

    fun setNotificationsInstant(instant: Boolean) {
        container.settings.setNotificationsInstant(instant)
        EventNotificationManager.syncBackgroundMonitoring(container.appContext, container)
    }

    fun toggleNotificationKind(kind: EventKind) {
        container.settings.toggleNotificationKind(kind)
    }

    fun onDeepLinkUri(raw: String) {
        NodeConnectionUri.parse(raw)?.let { parsed ->
            _pendingNodeUri.value = parsed
        }
    }

    fun consumePendingNodeUri() {
        _pendingNodeUri.value = null
    }

    fun onCameraNotificationLaunch(serial: String, recordingId: String?, seekMs: Long, eventTime: Long) {
        if (serial.isNotBlank()) {
            _pendingCameraLaunch.value = PendingCameraLaunch(serial, recordingId, seekMs, eventTime)
        }
    }

    fun consumePendingCameraLaunch() {
        _pendingCameraLaunch.value = null
    }

    fun clearNotice() = container.account.clearNotice()
    fun setTheme(mode: ThemeMode) = container.settings.setTheme(mode)
    fun setDynamicColor(enabled: Boolean) = container.settings.setDynamicColor(enabled)
    fun setQuality(quality: StreamQuality) = container.settings.setQuality(quality)
    fun setCameraOrder(serials: List<String>) = container.settings.setCameraOrder(serials)

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                    AppViewModel(container) as T
            }
    }
}

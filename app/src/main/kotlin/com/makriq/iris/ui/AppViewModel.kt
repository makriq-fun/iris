package com.makriq.iris.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.AppContainer
import com.makriq.iris.data.CameraReachability
import com.makriq.iris.data.SignInResult
import com.makriq.iris.data.ThemeMode
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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

    init {
        viewModelScope.launch {
            container.account.restore()
            val signed = container.account.state.value as? AccountState.SignedIn
            if (signed != null && signed.devices.isNotEmpty()) {
                container.cameraStatus.refreshAll(signed.devices)
            }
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
            val signed = container.account.state.value as? AccountState.SignedIn
            if (signed != null) {
                viewModelScope.launch { container.cameraStatus.refreshAll(signed.devices) }
            }
        }
        return result
    }

    fun onAppResumed() {
        viewModelScope.launch {
            container.account.refreshIfNeeded()
        }
    }

    fun refreshDevicesAndStatuses() {
        viewModelScope.launch {
            container.account.refreshDevices()
            val signed = container.account.state.value as? AccountState.SignedIn
            if (signed != null) {
                container.cameraStatus.refreshAll(signed.devices)
            }
        }
    }

    fun forgetPassword() {
        viewModelScope.launch { container.account.forgetPassword() }
    }

    fun signOut() {
        viewModelScope.launch { container.account.signOut() }
    }

    fun clearNotice() = container.account.clearNotice()
    fun setTheme(mode: ThemeMode) = container.settings.setTheme(mode)
    fun setDynamicColor(enabled: Boolean) = container.settings.setDynamicColor(enabled)
    fun setQuality(quality: StreamQuality) = container.settings.setQuality(quality)

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                    AppViewModel(container) as T
            }
    }
}

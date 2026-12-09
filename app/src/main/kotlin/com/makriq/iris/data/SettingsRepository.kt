package com.makriq.iris.data

import android.content.Context
import com.makriq.iris.protocol.randomAgentToken
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK }

class SettingsRepository(context: Context) {

    private val prefs = context.getSharedPreferences("iris_prefs", Context.MODE_PRIVATE)

    private val _theme = MutableStateFlow(readTheme())
    val theme: StateFlow<ThemeMode> = _theme.asStateFlow()

    private val _dynamicColor = MutableStateFlow(prefs.getBoolean(KEY_DYNAMIC, true))
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    private val _quality = MutableStateFlow(readQuality())
    val quality: StateFlow<StreamQuality> = _quality.asStateFlow()

    private val _regionId = MutableStateFlow(prefs.getString(KEY_REGION, "auto") ?: "auto")
    val regionId: StateFlow<String> = _regionId.asStateFlow()

    private val _cameraOrder = MutableStateFlow(CameraOrder.decode(prefs.getString(KEY_CAMERA_ORDER, null)))
    val cameraOrder: StateFlow<List<String>> = _cameraOrder.asStateFlow()

    fun setTheme(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.name).apply()
        _theme.value = mode
    }

    fun setDynamicColor(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DYNAMIC, enabled).apply()
        _dynamicColor.value = enabled
    }

    fun setQuality(quality: StreamQuality) {
        prefs.edit().putString(KEY_QUALITY, quality.name).apply()
        _quality.value = quality
    }

    fun setRegionId(regionId: String) {
        prefs.edit().putString(KEY_REGION, regionId).apply()
        _regionId.value = regionId
    }

    fun setCameraOrder(serials: List<String>) {
        val normalized = CameraOrder.decode(CameraOrder.encode(serials))
        prefs.edit().putString(KEY_CAMERA_ORDER, CameraOrder.encode(normalized)).apply()
        _cameraOrder.value = normalized
    }

    fun clientToken(): String {
        val existing = prefs.getString(KEY_CLIENT_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "c_" + randomAgentToken(24).lowercase()
        prefs.edit().putString(KEY_CLIENT_TOKEN, created).apply()
        return created
    }

    private fun readTheme(): ThemeMode = runCatching {
        ThemeMode.valueOf(prefs.getString(KEY_THEME, ThemeMode.SYSTEM.name)!!)
    }.getOrDefault(ThemeMode.SYSTEM)

    private fun readQuality(): StreamQuality = runCatching {
        StreamQuality.valueOf(prefs.getString(KEY_QUALITY, StreamQuality.HD.name)!!)
    }.getOrDefault(StreamQuality.HD)

    private companion object {
        const val KEY_THEME = "theme"
        const val KEY_DYNAMIC = "dynamic_color"
        const val KEY_QUALITY = "quality"
        const val KEY_REGION = "region"
        const val KEY_CLIENT_TOKEN = "client_token"
        const val KEY_CAMERA_ORDER = "camera_order"
    }
}

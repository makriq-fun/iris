package com.makriq.iris.data

import android.content.Context
import com.makriq.iris.protocol.alarm.EventKind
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

    private val _dynamicColor = MutableStateFlow(prefs.getBoolean(KEY_DYNAMIC, false))
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    private val _quality = MutableStateFlow(readQuality())
    val quality: StateFlow<StreamQuality> = _quality.asStateFlow()

    private val _regionId = MutableStateFlow(prefs.getString(KEY_REGION, "auto") ?: "auto")
    val regionId: StateFlow<String> = _regionId.asStateFlow()

    private val _cameraOrder = MutableStateFlow(CameraOrder.decode(prefs.getString(KEY_CAMERA_ORDER, null)))
    val cameraOrder: StateFlow<List<String>> = _cameraOrder.asStateFlow()

    private val _notificationsEnabled = MutableStateFlow(prefs.getBoolean(KEY_NOTIF_ENABLED, false))
    val notificationsEnabled: StateFlow<Boolean> = _notificationsEnabled.asStateFlow()

    private val _notificationsInstant = MutableStateFlow(prefs.getBoolean(KEY_NOTIF_INSTANT, true))
    val notificationsInstant: StateFlow<Boolean> = _notificationsInstant.asStateFlow()

    private val _notificationKinds = MutableStateFlow(readNotificationKinds())
    val notificationKinds: StateFlow<Set<EventKind>> = _notificationKinds.asStateFlow()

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

    fun setNotificationsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIF_ENABLED, enabled).apply()
        if (enabled && lastNotifiedEventEpochMs() == 0L) {
            setLastNotifiedEventEpochMs(System.currentTimeMillis())
        }
        _notificationsEnabled.value = enabled
    }

    fun setNotificationsInstant(instant: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIF_INSTANT, instant).apply()
        _notificationsInstant.value = instant
    }

    fun toggleNotificationKind(kind: EventKind) {
        val current = _notificationKinds.value
        val next = if (kind in current) current - kind else current + kind
        val serialized = next.joinToString(",") { it.name }
        prefs.edit().putString(KEY_NOTIF_KINDS, serialized).apply()
        _notificationKinds.value = next
    }

    fun lastNotifiedEventEpochMs(): Long = prefs.getLong(KEY_LAST_NOTIF_EPOCH_MS, 0L)

    fun setLastNotifiedEventEpochMs(epochMs: Long) {
        if (epochMs > lastNotifiedEventEpochMs()) {
            prefs.edit().putLong(KEY_LAST_NOTIF_EPOCH_MS, epochMs).apply()
        }
    }

    fun clientToken(): String {
        val existing = prefs.getString(KEY_CLIENT_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "c_" + randomAgentToken(24).lowercase()
        prefs.edit().putString(KEY_CLIENT_TOKEN, created).apply()
        return created
    }

    fun cameraVideoAspect(serial: String): Float? {
        if (serial.isBlank()) return null
        val key = KEY_CAMERA_ASPECT_PREFIX + serial
        if (!prefs.contains(key)) return null
        val value = prefs.getFloat(key, -1f)
        return value.takeIf { it.isFinite() && it in MIN_VALID_ASPECT..MAX_VALID_ASPECT }
    }

    fun setCameraVideoAspect(serial: String, aspect: Float) {
        if (serial.isBlank() || !aspect.isFinite() || aspect !in MIN_VALID_ASPECT..MAX_VALID_ASPECT) return
        val existing = cameraVideoAspect(serial)
        if (existing != null && kotlin.math.abs(existing - aspect) < 0.01f) return
        prefs.edit().putFloat(KEY_CAMERA_ASPECT_PREFIX + serial, aspect).apply()
    }

    private fun readTheme(): ThemeMode = runCatching {
        ThemeMode.valueOf(prefs.getString(KEY_THEME, ThemeMode.SYSTEM.name)!!)
    }.getOrDefault(ThemeMode.SYSTEM)

    private fun readQuality(): StreamQuality = runCatching {
        StreamQuality.valueOf(prefs.getString(KEY_QUALITY, StreamQuality.HD.name)!!)
    }.getOrDefault(StreamQuality.HD)

    private fun readNotificationKinds(): Set<EventKind> {
        val raw = prefs.getString(KEY_NOTIF_KINDS, null)
            ?: return DEFAULT_NOTIFICATION_KINDS
        if (raw.isBlank()) return emptySet()
        return raw.split(',')
            .mapNotNull { token -> runCatching { EventKind.valueOf(token.trim()) }.getOrNull() }
            .toSet()
    }

    companion object {
        val DEFAULT_NOTIFICATION_KINDS: Set<EventKind> = setOf(
            EventKind.HUMAN,
            EventKind.VEHICLE,
            EventKind.DOORBELL,
            EventKind.MOTION,
            EventKind.PET,
            EventKind.FACE,
            EventKind.LINE_CROSS,
            EventKind.AREA_INTRUSION,
        )

        private const val KEY_THEME = "theme"
        private const val KEY_DYNAMIC = "dynamic_color"
        private const val KEY_QUALITY = "quality"
        private const val KEY_REGION = "region"
        private const val KEY_CLIENT_TOKEN = "client_token"
        private const val KEY_CAMERA_ORDER = "camera_order"
        private const val KEY_NOTIF_ENABLED = "notif_enabled"
        private const val KEY_NOTIF_INSTANT = "notif_instant"
        private const val KEY_NOTIF_KINDS = "notif_kinds"
        private const val KEY_LAST_NOTIF_EPOCH_MS = "last_notif_epoch_ms"
        private const val KEY_CAMERA_ASPECT_PREFIX = "camera_aspect_"
        private const val MIN_VALID_ASPECT = 0.3f
        private const val MAX_VALID_ASPECT = 4.0f
    }
}

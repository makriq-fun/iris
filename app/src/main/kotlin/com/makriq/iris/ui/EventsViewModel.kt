package com.makriq.iris.ui

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.makriq.iris.core.AppError
import com.makriq.iris.core.toAppError
import com.makriq.iris.data.AccountState
import com.makriq.iris.data.AppContainer
import com.makriq.iris.data.NodeClient
import com.makriq.iris.protocol.node.NodeEventDto
import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.alarm.AlarmEvent
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.ams.ServiceCode
import java.time.LocalDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class EventsUiState(
    val selectedSerial: String? = null,
    val selectedFilter: EventKind? = null,
    val events: List<AlarmEvent> = emptyList(),
    val failedCameras: Int = 0,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val error: AppError? = null,
) {
    val visibleEvents: List<AlarmEvent>
        get() = if (selectedFilter == null) events else events.filter { it.kind == selectedFilter }
}

/**
 * Dedicated ViewModel for the Events feed (supports both Direct iCSee PMS and Iris Node).
 */
class EventsViewModel(private val container: AppContainer) : ViewModel() {

    private val _uiState = MutableStateFlow(EventsUiState())
    val uiState: StateFlow<EventsUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null

    fun ensureInitialized(defaultSerial: String?) {
        if (fetchJob != null || defaultSerial == null) return
        selectCamera(null)
    }

    fun ensureCameraLoaded(serial: String) {
        if (fetchJob != null && _uiState.value.selectedSerial == serial) return
        selectCamera(serial)
    }

    fun selectCamera(serial: String?) {
        if (_uiState.value.selectedSerial == serial && _uiState.value.events.isNotEmpty()) return
        _uiState.update { EventsUiState(selectedSerial = serial, selectedFilter = it.selectedFilter) }
        loadEvents(serial, isRefresh = false)
    }

    fun selectFilter(kind: EventKind?) {
        _uiState.update { it.copy(selectedFilter = kind) }
    }

    fun refresh() = loadEvents(_uiState.value.selectedSerial, isRefresh = true)

    suspend fun saveEventBitmap(bitmap: Bitmap): Boolean =
        container.snapshots.saveToGallery(bitmap, namePrefix = "iris_event") != null

    private fun loadEvents(serial: String?, isRefresh: Boolean) {
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    loading = !isRefresh && it.events.isEmpty(),
                    refreshing = isRefresh,
                    error = null,
                )
            }
            val targets = if (serial != null) listOf(serial) else when (val account = container.account.state.value) {
                is AccountState.SignedIn -> account.devices.map { it.serial }
                is AccountState.NodeSignedIn -> account.devices.map { it.serial }
                else -> emptyList()
            }
            val permits = Semaphore(3)
            val results = coroutineScope {
                targets.map { target ->
                    async {
                        permits.withPermit {
                            runCatching { fetchCamera(target, isRefresh) }.also { ensureActive() }
                        }
                    }
                }.awaitAll()
            }
            ensureActive()
            val failed = results.count { it.isFailure }
            val events = results.flatMap { it.getOrNull().orEmpty() }
                .sortedByDescending { it.time }
            _uiState.update {
                it.copy(
                    events = if (failed > 0 && failed == results.size) it.events else events,
                    failedCameras = failed,
                    loading = false,
                    refreshing = false,
                    error = if (events.isEmpty()) results.firstNotNullOfOrNull { it.exceptionOrNull() }?.toAppError() else null,
                )
            }
        }
    }

    private suspend fun fetchCamera(serial: String, isRefresh: Boolean): List<AlarmEvent> {
        val node = container.account.currentNodeClient
        return if (node != null) {
            node.fetchEvents(serial = serial, limit = 80).map { node.toAlarmEvent(it, serial) }
        } else {
            val fresh = container.account.ensureFreshDevice(serial, force = isRefresh)
                ?: error("Камера не найдена")
            val pms = fresh.code(ServiceCode.PMS)
                ?: error("У камеры отсутствует код сервиса событий")
            val now = LocalDateTime.now()
            container.alarm.query(
                serial = fresh.serial,
                pmsCode = pms,
                ownerId = fresh.ownerId,
                from = now.minusDays(7),
                to = now,
                pageSize = 60,
            ).map { it.copy(serial = serial) }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                    EventsViewModel(container) as T
            }
    }
}

internal fun NodeClient.toAlarmEvent(dto: NodeEventDto, serial: String): AlarmEvent {
    val kind = runCatching { EventKind.valueOf(dto.kind.uppercase()) }
        .getOrElse { AlarmClient.classify(dto.rawEvent) }
    val parsedTime = if (dto.epochMs > 0) {
        LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(dto.epochMs), java.time.ZoneId.systemDefault())
    } else {
        runCatching { LocalDateTime.parse(dto.timeText, AlarmClient.TIME_FORMAT) }.getOrNull()
    }
    return AlarmEvent(
        id = dto.id,
        timeText = parsedTime?.format(AlarmClient.TIME_FORMAT) ?: dto.timeText,
        time = parsedTime,
        kind = kind,
        rawEvent = dto.rawEvent,
        channel = dto.channel,
        imageUrl = if (dto.hasImage) eventImageUrl(dto.imagePath) else "",
        deviceUt = 0L,
        deviceTz = "",
        serial = dto.serial.ifBlank { serial },
        epochMs = dto.epochMs,
        recordingId = dto.recordingId,
        recordingOffsetSeconds = dto.recordingOffsetSeconds,
    )
}

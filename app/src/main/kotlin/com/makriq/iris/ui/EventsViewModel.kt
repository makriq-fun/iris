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
import com.makriq.iris.protocol.alarm.AlarmEvent
import com.makriq.iris.protocol.alarm.EventKind
import com.makriq.iris.protocol.ams.ServiceCode
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDateTime

data class EventsUiState(
    val selectedSerial: String? = null,
    val selectedFilter: EventKind? = null,
    val events: List<AlarmEvent> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val error: AppError? = null,
) {
    val visibleEvents: List<AlarmEvent>
        get() = if (selectedFilter == null) events else events.filter { it.kind == selectedFilter }
}

/**
 * Dedicated ViewModel for the Events feed.
 * Cancels stale in-flight fetches on camera switch, never double-fetches,
 * automatically refreshes expired `pms` authcodes, and surfaces real errors.
 */
class EventsViewModel(private val container: AppContainer) : ViewModel() {

    private val _uiState = MutableStateFlow(EventsUiState())
    val uiState: StateFlow<EventsUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null

    fun ensureInitialized(defaultSerial: String?) {
        if (_uiState.value.selectedSerial != null || defaultSerial == null) return
        selectCamera(defaultSerial)
    }

    fun selectCamera(serial: String) {
        if (_uiState.value.selectedSerial == serial && _uiState.value.events.isNotEmpty()) return
        _uiState.update { it.copy(selectedSerial = serial, error = null) }
        loadEvents(serial = serial, isRefresh = false)
    }

    fun selectFilter(kind: EventKind?) {
        _uiState.update { it.copy(selectedFilter = kind) }
    }

    fun refresh() {
        val serial = _uiState.value.selectedSerial
            ?: (container.account.state.value as? AccountState.SignedIn)?.devices?.firstOrNull()?.serial
            ?: return
        loadEvents(serial = serial, isRefresh = true)
    }

    suspend fun saveEventBitmap(bitmap: Bitmap): Boolean =
        container.snapshots.saveToGallery(bitmap, namePrefix = "iris_event") != null

    private fun loadEvents(serial: String, isRefresh: Boolean) {
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    loading = !isRefresh && it.events.isEmpty(),
                    refreshing = isRefresh,
                    error = null,
                )
            }
            val result = runCatching {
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
                )
            }
            result.fold(
                onSuccess = { list ->
                    _uiState.update {
                        it.copy(
                            events = list,
                            loading = false,
                            refreshing = false,
                            error = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            loading = false,
                            refreshing = false,
                            error = err.toAppError(),
                        )
                    }
                },
            )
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

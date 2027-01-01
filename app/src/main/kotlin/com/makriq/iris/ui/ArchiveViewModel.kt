package com.makriq.iris.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.makriq.iris.core.AppError
import com.makriq.iris.core.toAppError
import com.makriq.iris.data.AppContainer
import com.makriq.iris.media.ArchiveItem
import com.makriq.iris.protocol.alarm.AlarmClient
import com.makriq.iris.protocol.alarm.AlarmEvent
import java.time.Instant
import java.time.ZoneId
import com.makriq.iris.protocol.CameraConnection
import com.makriq.iris.protocol.node.NodeRecordingDayDto
import com.makriq.iris.protocol.node.NodeRecordingDto
import com.makriq.iris.protocol.rps.RecordingEntry
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

data class ArchiveUiState(
    val selectedSerial: String? = null,
    val isNodeArchive: Boolean = false,
    val day: LocalDate = LocalDate.now(),
    val pinnedOnly: Boolean = false,
    val availableDays: Map<LocalDate, NodeRecordingDayDto> = emptyMap(),
    val events: List<AlarmEvent> = emptyList(),
    val recordings: List<ArchiveItem> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val downloadingId: String? = null,
    val pinningId: String? = null,
    val error: AppError? = null,
)

/**
 * Independent ViewModel for browsing camera recordings (both Iris Node server archive
 * and direct iCSee SD-card recordings) without starting a live camera stream.
 */
class ArchiveViewModel(private val container: AppContainer) : ViewModel() {

    private val isNodeMode: Boolean get() = container.account.currentNodeClient != null

    private val _uiState = MutableStateFlow(ArchiveUiState(isNodeArchive = isNodeMode))
    val uiState: StateFlow<ArchiveUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var daysJob: Job? = null

    fun ensureInitialized(defaultSerial: String?) {
        val current = _uiState.value
        if (current.selectedSerial != null) {
            if (loadJob == null && current.recordings.isEmpty() && !current.loading) {
                loadForCurrent(isRefresh = false)
            }
            return
        }
        if (defaultSerial != null) {
            selectCamera(defaultSerial)
        }
    }

    fun selectCamera(serial: String) {
        val current = _uiState.value
        val nodeArchive = isNodeMode
        if (current.selectedSerial == serial &&
            current.isNodeArchive == nodeArchive &&
            (loadJob != null || current.recordings.isNotEmpty())
        ) {
            return
        }
        _uiState.update {
            it.copy(
                selectedSerial = serial,
                isNodeArchive = nodeArchive,
                availableDays = if (it.selectedSerial == serial) it.availableDays else emptyMap(),
                recordings = if (it.selectedSerial == serial) it.recordings else emptyList(),
                pinnedOnly = if (nodeArchive) it.pinnedOnly else false,
                error = null,
            )
        }
        loadAvailableDays(serial)
        loadRecordings(
            serial = serial,
            day = _uiState.value.day,
            pinnedOnly = _uiState.value.pinnedOnly,
            isRefresh = false,
        )
    }

    fun selectDay(day: LocalDate) {
        val serial = _uiState.value.selectedSerial ?: return
        _uiState.update { it.copy(day = day, pinnedOnly = false) }
        loadRecordings(serial = serial, day = day, pinnedOnly = false, isRefresh = false)
    }

    fun setPinnedOnly(pinnedOnly: Boolean) {
        val serial = _uiState.value.selectedSerial ?: return
        _uiState.update { it.copy(pinnedOnly = pinnedOnly) }
        loadRecordings(serial = serial, day = _uiState.value.day, pinnedOnly = pinnedOnly, isRefresh = false)
    }

    fun refresh() {
        val serial = _uiState.value.selectedSerial ?: return
        _uiState.update { it.copy(isNodeArchive = isNodeMode) }
        loadAvailableDays(serial)
        loadForCurrent(isRefresh = true)
    }

    suspend fun togglePinRecording(item: ArchiveItem): Boolean {
        val node = container.account.currentNodeClient ?: return false
        val id = item.nodeRecordingId ?: return false
        val nextPinned = !item.pinned
        _uiState.update { it.copy(pinningId = id) }
        return try {
            val confirmed = runCatching { node.setRecordingPinned(id, nextPinned) }.getOrNull() ?: return false
            syncPinnedState(id, confirmed)
            true
        } finally {
            _uiState.update { it.copy(pinningId = null) }
        }
    }

    fun syncPinnedState(recordingId: String, pinned: Boolean) {
        _uiState.update { st ->
            val updatedList = st.recordings.mapNotNull { row ->
                if (row.nodeRecordingId != recordingId) {
                    row
                } else if (st.pinnedOnly && !pinned) {
                    null
                } else {
                    row.copy(pinned = pinned)
                }
            }
            st.copy(recordings = updatedList)
        }
    }

    suspend fun saveNodeRecording(item: ArchiveItem): Boolean {
        val node = container.account.currentNodeClient ?: return false
        val id = item.nodeRecordingId ?: return false
        _uiState.update { it.copy(downloadingId = id) }
        return try {
            val fileName = item.entry.fileName.ifBlank { "iris_${id}.mp4" }
            val uri = container.snapshots.saveVideoToGallery(fileName) { out ->
                node.downloadRecordingToStream(id, out)
            }
            uri != null
        } finally {
            _uiState.update { it.copy(downloadingId = null) }
        }
    }

    private fun loadForCurrent(isRefresh: Boolean) {
        val current = _uiState.value
        val serial = current.selectedSerial ?: return
        loadRecordings(
            serial = serial,
            day = current.day,
            pinnedOnly = current.pinnedOnly,
            isRefresh = isRefresh,
        )
    }

    private fun loadAvailableDays(serial: String) {
        daysJob?.cancel()
        val node = container.account.currentNodeClient ?: return
        daysJob = viewModelScope.launch {
            val days = runCatching { node.fetchRecordingDays(serial) }.getOrDefault(emptyList())
            val map = days.mapNotNull { dto ->
                runCatching { LocalDate.parse(dto.date) to dto }.getOrNull()
            }.toMap()
            if (_uiState.value.selectedSerial == serial) {
                _uiState.update { it.copy(availableDays = map) }
            }
        }
    }

    private fun loadRecordings(
        serial: String,
        day: LocalDate,
        pinnedOnly: Boolean,
        isRefresh: Boolean,
    ) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isNodeArchive = isNodeMode,
                    events = if (isRefresh) it.events else emptyList(),
                    loading = !isRefresh,
                    refreshing = isRefresh,
                    error = null,
                )
            }
            val result = fetchRecordings(serial, day, pinnedOnly)
            if (!isActive || _uiState.value.selectedSerial != serial) return@launch
            result.fold(
                onSuccess = { list ->
                    _uiState.update {
                        it.copy(
                            recordings = list,
                            loading = false,
                            refreshing = false,
                            error = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            recordings = if (isRefresh) it.recordings else emptyList(),
                            loading = false,
                            refreshing = false,
                            error = err.toAppError(),
                        )
                    }
                },
            )
            val node = container.account.currentNodeClient
            if (node != null && !pinnedOnly && result.isSuccess) {
                val events = runCatching { node.fetchEvents(serial, 500) }.getOrNull() ?: return@launch
                if (isActive) _uiState.update { it.copy(events = events.map { row -> node.toAlarmEvent(row, serial) }) }
            }
        }
    }

    private suspend fun fetchRecordings(
        serial: String,
        day: LocalDate,
        pinnedOnly: Boolean,
    ): Result<List<ArchiveItem>> {
        val node = container.account.currentNodeClient
        if (node != null) {
            return runCatching {
                if (pinnedOnly) {
                    node.fetchRecordings(serial, day, pinnedOnly = true).map { it.toArchiveItem() }
                } else {
                    val zone = ZoneId.systemDefault()
                    val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
                    val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    node.recordingWindow(serial, from - 3_600_000L, to - 1)
                        .filter { it.startEpochMs <= 0 || it.startEpochMs + it.durationSeconds * 1000L > from }
                        .map { it.toArchiveItem() }
                }
            }
        }

        val from = day.atStartOfDay()
        val to = day.atTime(23, 59, 59)
        return withContext(Dispatchers.IO) {
            runCatching {
                val fresh = container.account.ensureFreshDevice(serial)
                    ?: error("Камера не найдена в аккаунте")
                CameraConnection(
                    device = fresh,
                    status = container.status,
                    agent = container.agent,
                    clientToken = container.clientToken,
                ).queryRecordings(from, to).map { ArchiveItem(entry = it) }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        loadJob?.cancel()
        daysJob?.cancel()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                    ArchiveViewModel(container) as T
            }
    }
}

private fun localTime(time: Long): String =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(AlarmClient.TIME_FORMAT)

internal fun NodeRecordingDto.toArchiveItem() = ArchiveItem(
    entry = RecordingEntry(
        fileName = fileName.ifBlank { "${id}.mp4" },
        startTime = if (startEpochMs > 0) localTime(startEpochMs) else startTime,
        endTime = if (startEpochMs > 0) localTime(startEpochMs + durationSeconds * 1000L) else endTime,
        durationSeconds = durationSeconds,
        channel = 0,
        fileLength = sizeBytes,
    ),
    nodeRecordingId = id,
    triggerKind = triggerKind,
    sizeBytes = sizeBytes,
    startEpochMs = startEpochMs,
    pinned = pinned,
)

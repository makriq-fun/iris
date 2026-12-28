package com.makriq.iris.ui

import android.content.Context
import android.graphics.Bitmap
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.makriq.iris.core.AppError
import com.makriq.iris.core.toAppError
import com.makriq.iris.data.AppContainer
import com.makriq.iris.media.ArchiveItem
import com.makriq.iris.media.LivePlayer
import com.makriq.iris.media.PlaybackState
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.node.NodeRecordingDayDto
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

data class ArchiveUiState(
    val open: Boolean = false,
    val isNodeArchive: Boolean = false,
    val day: LocalDate = LocalDate.now(),
    val pinnedOnly: Boolean = false,
    val availableDays: Map<LocalDate, NodeRecordingDayDto> = emptyMap(),
    val recordings: List<ArchiveItem> = emptyList(),
    val loading: Boolean = false,
    val downloadingId: String? = null,
    val pinningId: String? = null,
    val error: AppError? = null,
)

/**
 * ViewModel scoped to the Live destination.
 */
class LiveViewModel(
    context: Context,
    private val container: AppContainer,
    val serial: String,
    initialRecordingId: String? = null,
    initialSeekMs: Long = 0L,
) : ViewModel() {

    val device: CameraDevice? get() = container.account.camera(serial)
    val isNodeMode: Boolean get() = container.account.currentNodeClient != null

    private val player = LivePlayer(context.applicationContext, container, viewModelScope)
    val playbackState: StateFlow<PlaybackState> = player.state

    private val _archiveState = MutableStateFlow(
        ArchiveUiState(isNodeArchive = isNodeMode),
    )
    val archiveState: StateFlow<ArchiveUiState> = _archiveState.asStateFlow()

    private var archiveJob: Job? = null

    init {
        player.open(
            serial = serial,
            quality = container.settings.quality.value,
            initialRecordingId = initialRecordingId,
            initialSeekMs = initialSeekMs,
        )
    }

    fun attachSurface(surface: Surface?) = player.attachSurface(surface)
    fun setQuality(quality: StreamQuality) = player.setQuality(quality)
    fun toggleAudio() = player.toggleAudio()
    fun togglePlayPause() = player.togglePlayPause()
    fun cyclePlaybackSpeed() = player.cyclePlaybackSpeed()
    fun seekTo(positionMs: Long) = player.seekTo(positionMs)
    fun playEvent(recordingId: String, offsetMs: Long) {
        player.open(serial, playbackState.value.quality, recordingId, offsetMs)
    }

    fun playNextArchive() = player.playNextArchive()
    fun clearInfoMessage() = player.clearInfoMessage()
    fun retry() = player.retry()
    fun returnToLive() = player.returnToLive()
    fun ptz(direction: PtzDirection, pressed: Boolean) = player.ptz(direction, pressed)
    fun onBackground() = player.onBackground()
    fun onForeground() = player.onForeground()

    fun openArchive() {
        _archiveState.update { it.copy(open = true, isNodeArchive = isNodeMode) }
        if (isNodeMode) {
            viewModelScope.launch {
                val days = player.loadRecordingDays()
                val map = days.mapNotNull { dto ->
                    runCatching { LocalDate.parse(dto.date) to dto }.getOrNull()
                }.toMap()
                _archiveState.update { it.copy(availableDays = map) }
            }
        }
        loadArchiveForDay(_archiveState.value.day, _archiveState.value.pinnedOnly)
    }

    fun closeArchive() {
        archiveJob?.cancel()
        _archiveState.update { it.copy(open = false) }
    }

    fun selectArchiveDay(day: LocalDate) {
        _archiveState.update { it.copy(day = day, pinnedOnly = false) }
        loadArchiveForDay(day, pinnedOnly = false)
    }

    fun setPinnedOnly(pinnedOnly: Boolean) {
        _archiveState.update { it.copy(pinnedOnly = pinnedOnly) }
        loadArchiveForDay(_archiveState.value.day, pinnedOnly = pinnedOnly)
    }

    fun playArchive(item: ArchiveItem) {
        val currentList = _archiveState.value.recordings
        closeArchive()
        player.playArchive(item, initialSeekMs = 0L, playlist = currentList)
    }

    suspend fun togglePinRecording(item: ArchiveItem): Boolean {
        val node = container.account.currentNodeClient ?: return false
        val id = item.nodeRecordingId ?: return false
        val nextPinned = !item.pinned
        _archiveState.update { it.copy(pinningId = id) }
        return try {
            val confirmed = runCatching { node.setRecordingPinned(id, nextPinned) }.getOrNull() ?: return false
            _archiveState.update { st ->
                val updatedList = st.recordings.mapNotNull { row ->
                    if (row.nodeRecordingId != id) {
                        row
                    } else if (st.pinnedOnly && !confirmed) {
                        null
                    } else {
                        row.copy(pinned = confirmed)
                    }
                }
                st.copy(recordings = updatedList)
            }
            if (playbackState.value.nodeRecordingId == id) {
                player.updateCurrentPinned(confirmed)
            }
            true
        } finally {
            _archiveState.update { it.copy(pinningId = null) }
        }
    }

    suspend fun toggleCurrentRecordingPinned(): Boolean? {
        val node = container.account.currentNodeClient ?: return null
        val st = playbackState.value
        val id = st.nodeRecordingId ?: return null
        val nextPinned = !st.isCurrentPinned
        val confirmed = runCatching { node.setRecordingPinned(id, nextPinned) }.getOrNull() ?: return null
        player.updateCurrentPinned(confirmed)
        _archiveState.update { arch ->
            arch.copy(
                recordings = arch.recordings.map {
                    if (it.nodeRecordingId == id) it.copy(pinned = confirmed) else it
                },
            )
        }
        return confirmed
    }

    suspend fun saveNodeRecording(item: ArchiveItem): Boolean {
        val node = container.account.currentNodeClient ?: return false
        val id = item.nodeRecordingId ?: return false
        _archiveState.update { it.copy(downloadingId = id) }
        return try {
            val fileName = item.entry.fileName.ifBlank { "iris_${id}.mp4" }
            val uri = container.snapshots.saveVideoToGallery(fileName) { out ->
                node.downloadRecordingToStream(id, out)
            }
            uri != null
        } finally {
            _archiveState.update { it.copy(downloadingId = null) }
        }
    }

    suspend fun saveCurrentNodeRecording(): Boolean {
        val st = playbackState.value
        val id = st.nodeRecordingId ?: return false
        val entry = st.recording ?: return false
        return saveNodeRecording(ArchiveItem(entry = entry, nodeRecordingId = id))
    }

    suspend fun saveSnapshot(bitmap: Bitmap): Boolean {
        val uri = container.snapshots.saveToGallery(bitmap, namePrefix = "iris")
        container.snapshots.savePreviewThumbnail(serial, bitmap)
        return uri != null
    }

    fun updatePreviewThumbnail(bitmap: Bitmap) {
        viewModelScope.launch {
            container.snapshots.savePreviewThumbnail(serial, bitmap)
        }
    }

    private fun loadArchiveForDay(day: LocalDate, pinnedOnly: Boolean) {
        archiveJob?.cancel()
        archiveJob = viewModelScope.launch {
            _archiveState.update { it.copy(loading = true, error = null) }
            val result = player.loadRecordings(day, pinnedOnly = pinnedOnly)
            result.fold(
                onSuccess = { list ->
                    _archiveState.update {
                        it.copy(recordings = list, loading = false, error = null)
                    }
                },
                onFailure = { err ->
                    _archiveState.update {
                        it.copy(recordings = emptyList(), loading = false, error = err.toAppError())
                    }
                },
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        archiveJob?.cancel()
        player.release()
    }

    companion object {
        fun factory(
            context: Context,
            container: AppContainer,
            serial: String,
            initialRecordingId: String? = null,
            initialSeekMs: Long = 0L,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                    LiveViewModel(context, container, serial, initialRecordingId, initialSeekMs) as T
            }
    }
}

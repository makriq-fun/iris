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
import com.makriq.iris.media.LivePlayer
import com.makriq.iris.media.PlaybackState
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.RecordingEntry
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
    val day: LocalDate = LocalDate.now(),
    val recordings: List<RecordingEntry> = emptyList(),
    val loading: Boolean = false,
    val error: AppError? = null,
)

/**
 * ViewModel scoped to the Live destination.
 * Owns [LivePlayer] cleanly outside Composition, handles lifecycle pause/resume,
 * archive queries (reusing active control session), and snapshot/thumbnail persistence.
 */
class LiveViewModel(
    context: Context,
    private val container: AppContainer,
    val serial: String,
) : ViewModel() {

    val device: CameraDevice? get() = container.account.camera(serial)

    private val player = LivePlayer(context.applicationContext, container, viewModelScope)
    val playbackState: StateFlow<PlaybackState> = player.state

    private val _archiveState = MutableStateFlow(ArchiveUiState())
    val archiveState: StateFlow<ArchiveUiState> = _archiveState.asStateFlow()

    private var archiveJob: Job? = null

    init {
        player.open(serial, container.settings.quality.value)
    }

    fun attachSurface(surface: Surface?) = player.attachSurface(surface)
    fun setQuality(quality: StreamQuality) = player.setQuality(quality)
    fun toggleAudio() = player.toggleAudio()
    fun retry() = player.retry()
    fun returnToLive() = player.returnToLive()
    fun ptz(direction: PtzDirection, pressed: Boolean) = player.ptz(direction, pressed)
    fun onBackground() = player.onBackground()
    fun onForeground() = player.onForeground()

    fun openArchive() {
        _archiveState.update { it.copy(open = true) }
        loadArchiveForDay(_archiveState.value.day)
    }

    fun closeArchive() {
        archiveJob?.cancel()
        _archiveState.update { it.copy(open = false) }
    }

    fun selectArchiveDay(day: LocalDate) {
        _archiveState.update { it.copy(day = day) }
        loadArchiveForDay(day)
    }

    fun playRecording(entry: RecordingEntry) {
        closeArchive()
        player.playRecording(entry)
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

    private fun loadArchiveForDay(day: LocalDate) {
        archiveJob?.cancel()
        archiveJob = viewModelScope.launch {
            _archiveState.update { it.copy(loading = true, error = null) }
            val result = player.loadRecordings(day)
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
        fun factory(context: Context, container: AppContainer, serial: String): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                    LiveViewModel(context, container, serial) as T
            }
    }
}

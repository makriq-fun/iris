package com.makriq.iris.ui

import android.content.Context
import android.graphics.Bitmap
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.makriq.iris.data.AppContainer
import com.makriq.iris.media.LivePlayer
import com.makriq.iris.media.PlaybackState
import com.makriq.iris.protocol.ams.CameraDevice
import com.makriq.iris.protocol.rps.PtzDirection
import com.makriq.iris.protocol.rps.StreamQuality
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel scoped to the Live / Archive Player destination.
 */
class LiveViewModel(
    context: Context,
    private val container: AppContainer,
    val serial: String,
    initialRecordingId: String? = null,
    initialSeekMs: Long = 0L,
    archiveToken: Long = 0L,
) : ViewModel() {

    val device: CameraDevice? get() = container.account.camera(serial)
    val isNodeMode: Boolean get() = container.account.currentNodeClient != null

    private val player = LivePlayer(context.applicationContext, container, viewModelScope)
    val playbackState: StateFlow<PlaybackState> = player.state

    init {
        val staged = container.consumeArchivePlayback(archiveToken, serial)
        player.open(
            serial = serial,
            quality = container.settings.quality.value,
            initialRecordingId = initialRecordingId,
            initialSeekMs = staged?.seekMs ?: initialSeekMs,
            initialArchive = staged?.item,
            initialPlaylist = staged?.playlist.orEmpty(),
        )
    }

    fun attachSurface(surface: Surface?) = player.attachSurface(surface)
    fun setQuality(quality: StreamQuality) = player.setQuality(quality)
    fun toggleAudio() = player.toggleAudio()
    fun togglePlayPause() = player.togglePlayPause()
    fun cyclePlaybackSpeed() = player.cyclePlaybackSpeed()
    fun seekTo(positionMs: Long) = player.seekTo(positionMs)
    fun playNextArchive() = player.playNextArchive()
    fun clearInfoMessage() = player.clearInfoMessage()
    fun retry() = player.retry()
    fun returnToLive() = player.returnToLive()
    fun ptz(direction: PtzDirection, pressed: Boolean) = player.ptz(direction, pressed)
    fun onBackground() = player.onBackground()
    fun onForeground() = player.onForeground()

    suspend fun toggleCurrentRecordingPinned(): Pair<String, Boolean>? {
        val node = container.account.currentNodeClient ?: return null
        val st = playbackState.value
        val id = st.nodeRecordingId ?: return null
        val nextPinned = !st.isCurrentPinned
        val confirmed = runCatching { node.setRecordingPinned(id, nextPinned) }.getOrNull() ?: return null
        player.updateCurrentPinned(confirmed)
        return id to confirmed
    }

    suspend fun saveCurrentNodeRecording(): Boolean {
        val node = container.account.currentNodeClient ?: return false
        val st = playbackState.value
        val id = st.nodeRecordingId ?: return false
        val entry = st.recording ?: return false
        val fileName = entry.fileName.ifBlank { "iris_${id}.mp4" }
        val uri = container.snapshots.saveVideoToGallery(fileName) { out ->
            node.downloadRecordingToStream(id, out)
        }
        return uri != null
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

    override fun onCleared() {
        super.onCleared()
        player.release()
    }

    companion object {
        fun factory(
            context: Context,
            container: AppContainer,
            serial: String,
            initialRecordingId: String? = null,
            initialSeekMs: Long = 0L,
            archiveToken: Long = 0L,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                    LiveViewModel(context, container, serial, initialRecordingId, initialSeekMs, archiveToken) as T
            }
    }
}

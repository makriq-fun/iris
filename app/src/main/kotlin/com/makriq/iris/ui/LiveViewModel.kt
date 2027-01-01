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
import com.makriq.iris.media.ArchiveTimeline
import com.makriq.iris.media.atTime
import com.makriq.iris.media.endMs
import com.makriq.iris.media.eventStart
import com.makriq.iris.media.PlayPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.Instant
import java.time.ZoneId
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
    eventTime: Long = 0L,
) : ViewModel() {

    val device: CameraDevice? get() = container.account.camera(serial)
    val isNodeMode: Boolean get() = container.account.currentNodeClient != null

    private val player = LivePlayer(context.applicationContext, container, viewModelScope)
    val playbackState: StateFlow<PlaybackState> = player.state

    private val history = MutableStateFlow(ArchiveTimeline(origin = if (isNodeMode) eventTime else 0L))
    val timeline: StateFlow<ArchiveTimeline> = history
    private var foreground = true

    init {
        val staged = container.consumeArchivePlayback(archiveToken, serial)
        val node = container.account.currentNodeClient
        val anchor = staged?.item?.startEpochMs ?: eventTime
        val quality = container.settings.quality.value
        if (node == null || anchor <= 0L) {
            player.open(serial, quality, initialRecordingId, initialSeekMs, staged?.item, staged?.playlist.orEmpty())
        } else {
            viewModelScope.launch {
                val zone = ZoneId.systemDefault()
                var day = Instant.ofEpochMilli(anchor).atZone(zone).toLocalDate()
                var first = true
                var waitingForEvent = false
                while (isActive) {
                    // Include segments spanning midnight and preload the following day.
                    val from = day.atStartOfDay(zone).toInstant().toEpochMilli() - 3_600_000L
                    val to = day.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli() - 1
                    val rows = runCatching { node.recordingWindow(serial, from, to) }.getOrNull()
                    if (!isActive) break
                    val clips = rows?.map { it.toArchiveItem() }?.sortedBy { it.startEpochMs }
                        ?: history.value.clips.ifEmpty { staged?.playlist.orEmpty().sortedBy { it.startEpochMs } }
                    val changed = first || clips != history.value.clips
                    history.value = history.value.copy(clips = clips)
                    val start = if (eventTime > 0) clips.eventStart(eventTime) else null
                    val target = start?.let { clips.atTime(it) }
                        ?: clips.find { it.nodeRecordingId == initialRecordingId } ?: staged?.item
                    if (first) {
                        val offset = if (start != null && target != null) start - target.startEpochMs else initialSeekMs
                        waitingForEvent = target == null && initialRecordingId == null
                        player.open(serial, quality, initialRecordingId, offset, target, clips)
                        if (!foreground) player.onBackground()
                        first = false
                    } else if (changed) {
                        player.updatePlaylist(clips)
                    }
                    if (changed) {
                        val events = runCatching { node.fetchEvents(serial, 500) }.getOrNull()
                        if (events != null) {
                            history.value = history.value.copy(events = events.map { node.toAlarmEvent(it, serial) })
                        }
                    }
                    while (isActive) {
                        delay(5_000)
                        if (!foreground) continue
                        val state = playbackState.value
                        if (state.isLive) {
                            if (!waitingForEvent || start != null || System.currentTimeMillis() - anchor > 3_600_000L) return@launch
                            break
                        }
                        val current = Instant.ofEpochMilli(state.clipStartMs).atZone(zone).toLocalDate()
                        if (state.clipStartMs > 0 && current != day) {
                            day = current
                            break
                        }
                        val edge = clips.lastOrNull()?.endMs ?: anchor
                        val waiting = state.phase == PlayPhase.PlaybackFinished && !state.hasNextArchive
                        val nearEnd = !state.isMediaPaused && edge - state.clipStartMs - state.positionMs < 20_000L
                        if (System.currentTimeMillis() - edge < 3_600_000L && (waiting || nearEnd)) break
                    }
                }
            }
        }
    }

    fun seekTime(time: Long) {
        val clips = history.value.clips
        val item = clips.atTime(time) ?: return
        if (playbackState.value.isLive) player.playArchive(item, time - item.startEpochMs, clips)
        else player.seekArchive(item, time - item.startEpochMs)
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
    fun onBackground() {
        foreground = false
        player.onBackground()
    }
    fun onForeground() {
        foreground = true
        player.onForeground()
    }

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
            eventTime: Long = 0L,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                    LiveViewModel(context, container, serial, initialRecordingId, initialSeekMs, archiveToken, eventTime) as T
            }
    }
}

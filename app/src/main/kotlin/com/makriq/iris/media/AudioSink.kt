package com.makriq.iris.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import com.makriq.iris.protocol.media.G711Alaw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Non-blocking G.711 A-law 8 kHz mono audio output.
 *
 * Incoming frames are pushed into a bounded [Channel] (`DROP_OLDEST`) so audio
 * playback never stalls the TCP video socket reader. Uses a reusable PCM buffer
 * and manages Android audio focus cleanly.
 */
class AudioSink(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val lock = Any()

    private var track: AudioTrack? = null
    private var focusRequest: AudioFocusRequest? = null
    private var drainJob: Job? = null
    private var channel = Channel<ByteArray>(capacity = 20, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Volatile
    var isMuted: Boolean = false
        set(value) {
            field = value
            if (value) {
                abandonFocus()
            } else if (track != null) {
                requestFocus()
            }
        }

    fun start() {
        synchronized(lock) {
            if (track != null) return
            val created = runCatching {
                val minBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(SAMPLE_RATE / 2)

                val attributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()

                AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                    .also { it.play() }
            }.onFailure { Log.w(TAG, "Audio output unavailable", it) }.getOrNull() ?: return

            track = created
            if (!isMuted) requestFocus()

            val activeChannel = Channel<ByteArray>(capacity = 20, onBufferOverflow = BufferOverflow.DROP_OLDEST)
            channel = activeChannel
            drainJob = scope.launch(Dispatchers.IO) {
                var pcmBuffer = ShortArray(1024)
                for (alaw in activeChannel) {
                    if (isMuted) continue
                    if (pcmBuffer.size < alaw.size) pcmBuffer = ShortArray(alaw.size)
                    val count = G711Alaw.decodeInto(alaw, pcmBuffer)
                    runCatching { created.write(pcmBuffer, 0, count) }
                }
            }
        }
    }

    /** Enqueues one A-law frame without blocking the caller. */
    fun enqueueAlaw(data: ByteArray) {
        if (data.isEmpty() || isMuted) return
        channel.trySend(data)
    }

    fun stop() = synchronized(lock) {
        channel.close()
        drainJob?.cancel()
        drainJob = null
        val active = track
        track = null
        if (active != null) {
            runCatching { active.pause() }
            runCatching { active.flush() }
            runCatching { active.release() }
        }
        abandonFocus()
    }

    private fun requestFocus() {
        val am = audioManager ?: return
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    isMuted = true
                }
            }
            .build()
            .also { focusRequest = it }
        runCatching { am.requestAudioFocus(req) }
    }

    private fun abandonFocus() {
        val am = audioManager ?: return
        val req = focusRequest ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
    }

    private companion object {
        const val TAG = "AudioSink"
        const val SAMPLE_RATE = 8_000
    }
}

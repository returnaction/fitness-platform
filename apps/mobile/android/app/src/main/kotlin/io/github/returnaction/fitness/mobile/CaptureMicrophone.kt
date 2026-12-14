package io.github.returnaction.fitness.mobile

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import kotlin.concurrent.thread

/** AudioRecord returns PCM even when Android has silenced this client. */
internal class CaptureMicrophone(
    private val audio: AudioManager,
    private val main: Handler,
    private val onFirstAudio: () -> Unit,
    private val onFailure: () -> Unit,
) {
    @Volatile private var closed = false
    private var recorder: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start() {
        thread(name = "capture-microphone") {
            try {
                val format = AudioFormat.Builder()
                    .setSampleRate(48_000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
                val input = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                    .setAudioFormat(format)
                    .build()
                try {
                    if (startInput(input)) read(input)
                } finally {
                    detachInput()
                    input.release()
                }
            } catch (_: RuntimeException) {
                if (!closed) main.post { if (!closed) onFailure() }
            }
        }
    }

    @Synchronized
    private fun startInput(input: AudioRecord): Boolean {
        if (closed) return false
        input.startRecording()
        recorder = input
        return true
    }

    @Synchronized
    private fun detachInput() {
        recorder = null
    }

    private fun read(input: AudioRecord) {
        val samples = ShortArray(960) // 20 ms, private to this capture.
        var first = true
        while (!closed) {
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            check(input.read(samples, 0, samples.size) > 0)
            check(!audio.isMicrophoneMute)
            if (Build.VERSION.SDK_INT >= 29) check(input.activeRecordingConfiguration?.isClientSilenced != true)
            if (first) {
                first = false
                main.post { if (!closed) onFirstAudio() }
            }
        }
    }

    @Synchronized
    fun stop() {
        closed = true
        // Unblock a pending read. Only the reader releases the recorder.
        try {
            recorder?.stop()
        } catch (_: IllegalStateException) {
            // The input has already disconnected.
        }
    }
}

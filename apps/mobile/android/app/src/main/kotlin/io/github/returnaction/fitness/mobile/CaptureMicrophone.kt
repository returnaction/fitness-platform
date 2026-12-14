package io.github.returnaction.fitness.mobile

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import java.nio.ByteBuffer

/** The encoder thread owns the recorder. The main thread can interrupt a pending read. */
internal class CaptureMicrophone(private val audio: AudioManager) {
    private var recorder: AudioRecord? = null
    @Volatile private var stopped = false

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start() {
        if (stopped) return
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        // Reserve one second of PCM while the encoder commits a part to private storage.
        recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            .setAudioFormat(format)
            .setBufferSizeInBytes(SAMPLE_RATE * Short.SIZE_BYTES)
            .build()
        recorder!!.startRecording()
    }

    /** Read up to 20 ms of PCM directly into the AAC input buffer. */
    fun read(buffer: ByteBuffer): Int {
        if (stopped) return 0
        val input = checkNotNull(recorder)
        val count = input.read(buffer, minOf(buffer.capacity(), SAMPLE_RATE / 50 * Short.SIZE_BYTES))
        if (stopped) return 0
        check(count > 0 && input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        // Android may silently supply PCM even when another app has taken the microphone.
        check(!audio.isMicrophoneMute)
        if (Build.VERSION.SDK_INT >= 29) check(input.activeRecordingConfiguration?.isClientSilenced != true)
        return count
    }

    @Synchronized
    fun stop() {
        stopped = true
        try {
            recorder?.stop()
        } catch (_: IllegalStateException) {
            // The input has already disconnected.
        }
    }

    @Synchronized
    fun release() {
        recorder?.release()
        recorder = null
    }

    companion object {
        const val SAMPLE_RATE = 48_000
    }
}

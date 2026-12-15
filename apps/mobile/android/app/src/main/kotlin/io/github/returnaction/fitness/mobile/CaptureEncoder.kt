package io.github.returnaction.fitness.mobile

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import java.io.IOException
import java.nio.ByteBuffer

/** Called on a single worker. Camera2 writes directly to AVC, AudioRecord to AAC. */
internal class CaptureEncoder(
    private val profile: CaptureProfile,
    private val size: Size,
    muxer: FragmentMuxer,
    private val onFirstVideo: () -> Unit,
    private val onFirstAudio: () -> Unit,
) : AutoCloseable {
    private val video = Track(
        onFormat = { muxer.videoFormat(it.bytes("csd-0"), it.bytes("csd-1")) },
        onSample = muxer::video,
    )
    private val audio = Track(
        onFormat = { muxer.audioFormat(it.bytes("csd-0")) },
        onSample = { bytes, pts, _ -> muxer.audio(bytes, pts) },
    )
    private var surface: Surface? = null

    fun prepare(): Surface {
        val avc = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            setInteger(MediaFormat.KEY_BIT_RATE, profile.videoBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            // Frequent IDRs let the muxer cut on the configured timeline even if a frame drops.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        video.configure(avc)
        val input = video.codec.createInputSurface()
        surface = input
        video.codec.start()

        val aac = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC, CaptureMicrophone.SAMPLE_RATE, 1,
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, profile.audioBitrate)
        }
        audio.configure(aac)
        audio.codec.start()
        return input
    }

    /** A zero-length read signals stop. Drain both codecs before closing the final fragment. */
    fun record(onStopped: () -> Unit, read: (ByteBuffer) -> Int) {
        var samples = 0L
        while (true) {
            val index = nextAudioBuffer()
            val count = read(checkNotNull(audio.codec.getInputBuffer(index)))
            val pts = samples * 1_000_000L / CaptureMicrophone.SAMPLE_RATE
            val flags = if (count == 0) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
            audio.codec.queueInputBuffer(index, 0, count, pts, flags)
            if (count == 0) break
            samples += count / Short.SIZE_BYTES
        }
        onStopped()
        video.codec.signalEndOfInputStream()
        // A failed hardware encoder must not keep the worker alive indefinitely on stop.
        val deadline = SystemClock.elapsedRealtime() + CODEC_TIMEOUT_MS
        while (!video.ended || !audio.ended) {
            check(SystemClock.elapsedRealtime() < deadline)
            video.drain(onFirstVideo, 5_000)
            audio.drain(onFirstAudio, 5_000)
        }
    }

    private fun nextAudioBuffer(): Int {
        val deadline = SystemClock.elapsedRealtime() + CODEC_TIMEOUT_MS
        do {
            video.drain(onFirstVideo)
            audio.drain(onFirstAudio)
            val index = audio.codec.dequeueInputBuffer(10_000)
            if (index >= 0) return index
        } while (SystemClock.elapsedRealtime() < deadline)
        error("AAC input stalled")
    }

    override fun close() {
        try {
            video.release()
        } finally {
            surface?.release()
            audio.release()
        }
    }

    private fun MediaFormat.bytes(name: String): ByteArray = checkNotNull(getByteBuffer(name)).copyBytes()

    private class Track(
        val onFormat: (MediaFormat) -> Unit,
        val onSample: (ByteArray, Long, Boolean) -> Unit,
    ) {
        lateinit var codec: MediaCodec
            private set
        var ended = false
            private set
        private val info = MediaCodec.BufferInfo()
        private var originUs: Long? = null

        fun configure(format: MediaFormat) {
            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
            codec = try {
                MediaCodec.createEncoderByType(mime)
            } catch (error: IOException) {
                // Codec creation can throw IOException even when private storage is writable.
                throw IllegalStateException(error)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }

        fun drain(onFirst: () -> Unit, waitUs: Long = 0) {
            while (!ended) {
                val index = codec.dequeueOutputBuffer(info, waitUs)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(codec.outputFormat)
                    index >= 0 -> consume(index, onFirst)
                }
            }
        }

        private fun consume(index: Int, onFirst: () -> Unit) {
            ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val bytes = try {
                if (info.size == 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
                checkNotNull(codec.getOutputBuffer(index)).copyBytes()
            } finally {
                codec.releaseOutputBuffer(index, false)
            }
            // Camera sensor and PCM sample counter have different origins.
            val start = originUs ?: info.presentationTimeUs.also {
                originUs = it
                onFirst()
            }
            onSample(bytes, info.presentationTimeUs - start, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
        }

        fun release() {
            if (::codec.isInitialized) codec.release()
        }
    }
}

private fun ByteBuffer.copyBytes(): ByteArray = ByteArray(remaining()).also { get(it) }

private const val CODEC_TIMEOUT_MS = 3_000L

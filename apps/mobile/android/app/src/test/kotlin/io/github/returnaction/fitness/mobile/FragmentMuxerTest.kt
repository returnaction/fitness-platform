package io.github.returnaction.fitness.mobile

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FragmentMuxerTest {
    private class Part(val number: Int, val ms: Int, val data: ByteArray)

    private val parts = mutableListOf<Part>()

    private fun muxer(seconds: Int, limit: Int = 10_000_000, rotation: Int = 0): FragmentMuxer {
        val muxer = FragmentMuxer(1280, 720, seconds, limit, rotation) { number, ms, data ->
            parts.add(Part(number, ms, data))
        }
        muxer.audioFormat(byteArrayOf(0x11, 0x88.toByte()))
        assertEquals(0, parts.size)
        muxer.videoFormat(byteArrayOf(0, 0, 0, 1, 0x67, 66, 0, 31), byteArrayOf(0, 0, 1, 0x68))
        return muxer
    }

    @Test
    fun frontCameraRotationOnlyChangesVideoTrackMatrix() {
        val identity = listOf(1, 0, 0, 0, 1, 0, 0, 0)
        val expected = listOf(
            listOf(0, -1, 0, 1, 0, 0, 0, 1280),
            identity,
            listOf(0, 1, 0, -1, 0, 0, 720, 0),
            listOf(-1, 0, 0, 0, -1, 0, 1280, 720),
        )
        expected.forEachIndexed { index, matrix ->
            parts.clear()
            muxer(10, rotation = frontCameraRotation(270, index * 90))
            val init = ByteBuffer.wrap(parts.single().data)
            val movie = init.boxes().last().children()
            fun checkTrack(track: Int, values: List<Int>) {
                val start = movie[track].children().first().end - 44
                assertEquals(values.map { it shl 16 } + (1 shl 30), List(9) { init.getInt(start + it * 4) })
            }
            checkTrack(1, matrix)
            checkTrack(2, identity)
        }
    }

    @Test
    fun finishPublishesExactlyTheNonEmptyRemainderAtFortyFortyAndAHalfAndFortyThreeSeconds() {
        for (duration in listOf(40_000, 40_500, 43_000)) {
            parts.clear()
            val muxer = muxer(10)
            var sample = 0L
            repeat(duration * 30 / 1000) { frame ->
                val pts = frame * 1_000_000L / 30
                val key = frame % 30 == 0
                muxer.video(byteArrayOf(if (key) 0x65 else 0x41), pts, key)
                while (sample * 1_024_000_000 / 48_000 <= pts) {
                    muxer.audio(byteArrayOf(7), sample * 1_024_000_000 / 48_000)
                    sample++
                }
            }
            muxer.finish()
            muxer.finish()
            val expected = mutableListOf(0, 10_000, 10_000, 10_000, 10_000)
            if (duration > 40_000) expected.add(duration - 40_000)
            assertEquals(expected, parts.map { it.ms })
            assertEquals((-1 until expected.size - 1).toList(), parts.map { it.number })
        }
    }

    @Test
    fun cutsAtSyncFramesAndKeepsBothDecodeTimelinesAcrossShortLastPart() {
        val muxer = muxer(10)
        var audioIndex = 0L
        repeat(23 * 30) { frame ->
            val pts = frame * 1_000_000L / 30
            val key = frame % 30 == 0
            muxer.video(byteArrayOf(0, 0, 1, if (key) 0x65 else 0x41), pts, key)
            while (audioIndex * 1_024_000_000 / 48_000 <= pts) {
                muxer.audio(byteArrayOf(7), audioIndex * 1_024_000_000 / 48_000)
                audioIndex++
            }
        }
        assertEquals(listOf(-1, 0, 1), parts.map { it.number })
        muxer.finish()
        assertEquals(listOf(-1, 0, 1, 2), parts.map { it.number })
        assertEquals(listOf(0, 10_000, 10_000, 3000), parts.map { it.ms })

        val init = ByteBuffer.wrap(parts.first().data)
        assertEquals(listOf("ftyp", "moov"), init.boxes().map { it.type })
        val movie = init.boxes().last().children()
        assertEquals(listOf("mvhd", "trak", "trak", "mvex"), movie.map { it.type })
        val video = movie[1].children().first()
        assertEquals(1280 shl 16, init.getInt(video.end - 8))
        assertEquals(720 shl 16, init.getInt(video.end - 4))

        var audioTime = 0L
        for (part in parts.drop(1)) {
            val media = ByteBuffer.wrap(part.data)
            val boxes = media.boxes()
            assertEquals(listOf("moof", "mdat"), boxes.map { it.type })
            val tracks = boxes.first().children().filter { it.type == "traf" }
            val frames = tracks.first().children()
            val sound = tracks.last().children()
            assertEquals(part.number * 10_000_000L, media.getLong(frames[1].body + 4))
            assertEquals(audioTime, media.getLong(sound[1].body + 4))
            val videoRun = frames[2].body
            val audioRun = sound[2].body
            val videoCount = media.getInt(videoRun + 4)
            assertEquals(part.ms * 30 / 1000, videoCount)
            assertEquals(boxes.last().body, media.getInt(videoRun + 8))
            assertEquals(0x02000000, media.getInt(videoRun + 20))
            assertEquals(boxes.last().body + videoCount * 5, media.getInt(audioRun + 8))
            val audioCount = media.getInt(audioRun + 4)
            repeat(audioCount) {
                assertEquals(1024, media.getInt(audioRun + 12 + it * 12))
            }
            audioTime += audioCount * 1024L
        }
        assertEquals(audioIndex * 1024, audioTime)
    }

    @Test
    fun configurableCutWaitsForAudioAndKeepsEachAnnexBNal() {
        val muxer = muxer(2)
        muxer.video(byteArrayOf(0, 0, 0, 1, 9, 8, 0, 0, 1, 0x65), 0, true)
        muxer.audio(byteArrayOf(42), 0)
        muxer.video(byteArrayOf(0x41), 1_950_000, false)
        muxer.video(byteArrayOf(0x65), 1_997_000, true)
        assertEquals(1, parts.size)
        muxer.audio(byteArrayOf(43), 2_000_000)
        assertEquals(1997, parts[1].ms)
        val data = parts[1].data
        val body = ByteBuffer.wrap(data).boxes().last().body
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 2, 9, 8, 0, 0, 0, 1, 0x65, 0, 0, 0, 1, 0x41, 42),
            data.copyOfRange(body, data.size),
        )
    }

    @Test
    fun missingSyncFrameOrMissingStreamCannotProduceAnInvalidPart() {
        val muxer = muxer(1)
        muxer.video(byteArrayOf(0x41), 0, false)
        assertThrows(IllegalStateException::class.java) { muxer.finish() }
        muxer.audio(byteArrayOf(7), 0)
        assertThrows(IllegalStateException::class.java) { muxer.finish() }
        assertEquals(listOf(-1), parts.map { it.number })
    }

    @Test
    fun missingBoundaryDoesNotAccumulateUnboundedSamples() {
        val muxer = muxer(1, limit = 1024)
        assertThrows(IllegalStateException::class.java) {
            repeat(10) { muxer.audio(ByteArray(512), it * 21_333L) }
        }
        assertEquals(listOf(-1), parts.map { it.number })
    }

    private inner class Box(val buffer: ByteBuffer, val type: String, val body: Int, val end: Int) {
        fun children() = buffer.boxes(body, end)
    }

    private fun ByteBuffer.boxes(start: Int = 0, end: Int = limit()): List<Box> {
        val result = mutableListOf<Box>()
        var cursor = start
        while (cursor < end) {
            val size = getInt(cursor)
            check(size in 8..(end - cursor))
            val type = String(array(), cursor + 4, 4, Charsets.US_ASCII)
            result.add(Box(this, type, cursor + 8, cursor + size))
            cursor += size
        }
        return result
    }
}

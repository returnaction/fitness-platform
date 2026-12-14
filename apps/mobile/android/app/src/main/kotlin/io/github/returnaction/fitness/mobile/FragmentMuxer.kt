package io.github.returnaction.fitness.mobile

import java.nio.ByteBuffer

// Front camera faces the viewer. Keep the recording unmirrored.
internal fun frontCameraRotation(sensorDegrees: Int, displayDegrees: Int) =
    (sensorDegrees + displayDegrees) % 360

/**
 * One encoder worker supplies AVC without B frames and raw AAC-LC on relative timelines.
 * An init and the following moof/mdat pairs form a single fragmented MP4 stream.
 */
internal class FragmentMuxer(
    private val width: Int,
    private val height: Int,
    fragmentDurationSeconds: Int,
    private val maxMediaPartSizeBytes: Int,
    private val rotationDegrees: Int,
    private val onPart: (number: Int, durationMs: Int, bytes: ByteArray) -> Unit,
) {
    // Allow three frames of jitter around the target key frame at 30 fps.
    private val earliestCutUs = fragmentDurationSeconds * 1_000_000L - 100_000L
    private val video = mutableListOf<Sample>()
    private val audio = mutableListOf<Sample>()
    private var bufferedBytes = 0L
    private var nextPart = 0
    private var videoConfig: AvcConfig? = null
    private var audioConfig: ByteArray? = null

    fun videoFormat(sps: ByteArray, pps: ByteArray) {
        videoConfig = AvcConfig(sps.withoutStartCode(), pps.withoutStartCode())
        writeInit()
    }

    fun audioFormat(asc: ByteArray) {
        audioConfig = asc
        writeInit()
    }

    private fun writeInit() {
        val avc = videoConfig ?: return
        val asc = audioConfig ?: return
        val header = ByteBuffer.allocate(2048 + avc.sps.size + avc.pps.size + asc.size)
        header.box("ftyp") {
            putInt(fourCC("iso6"))
            putInt(0)
            putInt(fourCC("iso6"))
            putInt(fourCC("mp41"))
        }
        header.box("moov") {
            box("mvhd") {
                skip(12) // version, flags, creation and modification times
                putInt(1000)
                putInt(0) // duration unknown until the recording ends
                putInt(1 shl 16)
                putShort(0x100)
                skip(10)
                identityMatrix()
                skip(24)
                putInt(3)
            }
            track(VIDEO, width, height, rotationDegrees) { avcEntry(width, height, avc) }
            track(AUDIO, 0, 0) { aacEntry(asc) }
            box("mvex") {
                for (id in VIDEO..AUDIO) box("trex") {
                    putInt(0)
                    putInt(id)
                    putInt(1) // sample description index
                    skip(12) // duration, size and flags come from trun
                }
            }
        }
        onPart(-1, 0, header.array().copyOf(header.position()))
    }

    fun video(data: ByteArray, ptsUs: Long, keyFrame: Boolean) {
        append(video, Sample(avcSample(data), ptsUs, keyFrame))
    }

    fun audio(data: ByteArray, ptsUs: Long) {
        append(audio, Sample(data, ptsUs, true))
    }

    private fun append(track: MutableList<Sample>, sample: Sample) {
        track.add(sample)
        bufferedBytes += sample.data.size
        // Bound memory if a codec stops delivering audio or sync frames. Allow lookahead
        // into the next part while waiting for both tracks to cross the boundary.
        check(bufferedBytes <= 2L * maxMediaPartSizeBytes)
        while (video.isNotEmpty() && audio.isNotEmpty()) {
            val target = video.first().ptsUs + earliestCutUs
            if (video.last().ptsUs < target || audio.last().ptsUs < target) return
            val cut = video.indexOfFirst { it.sync && it.ptsUs >= target }
            if (cut < 0 || audio.last().ptsUs < video[cut].ptsUs) return
            val audioCut = audio.indexOfFirst { it.ptsUs >= video[cut].ptsUs }
            emit(cut, audioCut, video[cut].ptsUs)
        }
    }

    fun finish() {
        if (video.isEmpty() && audio.isEmpty()) return
        check(video.isNotEmpty() && audio.isNotEmpty())
        emit(video.size, audio.size, video.last().ptsUs + 1_000_000 / 30)
    }

    private fun emit(videoCount: Int, audioCount: Int, endUs: Long) {
        val frames = video.subList(0, videoCount)
        val sound = audio.subList(0, audioCount)
        check(frames.first().sync && sound.isNotEmpty())
        val videoBytes = frames.sumOf { it.data.size }
        val payloadBytes = videoBytes + sound.sumOf { it.data.size }
        val audioEnd = audio.getOrNull(audioCount)?.audioTime() ?: (sound.last().audioTime() + 1024)
        val moof = ByteBuffer.allocate(256 + 12 * (videoCount + audioCount))
        moof.box("moof") {
            box("mfhd") {
                putInt(0)
                putInt(nextPart + 1)
            }
            val videoOffset = runBox(VIDEO, frames, endUs)
            val audioOffset = runBox(AUDIO, sound, audioEnd)
            val payloadOffset = position() + 8 // mdat header
            putInt(videoOffset, payloadOffset)
            putInt(audioOffset, payloadOffset + videoBytes)
        }
        val size = moof.position() + 8 + payloadBytes
        check(size <= maxMediaPartSizeBytes)
        val part = ByteBuffer.allocate(size)
        part.put(moof.array(), 0, moof.position())
        part.box("mdat") {
            frames.forEach { put(it.data) }
            sound.forEach { put(it.data) }
        }
        // Round absolute boundaries so millisecond rounding does not accumulate.
        val durationMs = (endUs + 500) / 1000 - (frames.first().ptsUs + 500) / 1000
        onPart(nextPart++, durationMs.toInt(), part.array())
        bufferedBytes -= payloadBytes
        frames.clear()
        sound.clear()
    }
}

private const val VIDEO = 1
private const val AUDIO = 2
private const val AUDIO_RATE = 48_000

private class Sample(val data: ByteArray, val ptsUs: Long, val sync: Boolean) {
    fun audioTime() = (ptsUs * AUDIO_RATE + 500_000) / 1_000_000
}

private class AvcConfig(val sps: ByteArray, val pps: ByteArray)

/** Returns the position of trun.data_offset, filled in once both tracks have been written. */
private fun ByteBuffer.runBox(id: Int, samples: List<Sample>, end: Long): Int {
    fun time(sample: Sample) = if (id == VIDEO) sample.ptsUs else sample.audioTime()
    var offset = 0
    box("traf") {
        box("tfhd") {
            putInt(0x020000) // addressing relative to moof
            putInt(id)
        }
        box("tfdt") {
            putInt(1 shl 24) // version 1, 64-bit decode time
            putLong(time(samples.first()))
        }
        box("trun") {
            putInt(0x0701) // data offset, per-sample duration, size, flags
            putInt(samples.size)
            offset = position()
            putInt(0)
            samples.forEachIndexed { index, sample ->
                val next = samples.getOrNull(index + 1)?.let { time(it) } ?: end
                val duration = next - time(sample)
                check(duration > 0)
                putInt(duration.toInt())
                putInt(sample.data.size)
                putInt(if (sample.sync) 0x02000000 else 0x01010000)
            }
        }
    }
    return offset
}

private fun ByteBuffer.track(id: Int, width: Int, height: Int, rotation: Int = 0, entry: ByteBuffer.() -> Unit) {
    val video = id == VIDEO
    box("trak") {
        box("tkhd") {
            putInt(3) // track enabled, in movie
            skip(8)
            putInt(id)
            skip(20)
            putShort(if (video) 0 else 0x100)
            skip(2)
            trackMatrix(rotation, width, height)
            putInt(width shl 16)
            putInt(height shl 16)
        }
        box("mdia") {
            box("mdhd") {
                skip(12)
                putInt(if (video) 1_000_000 else AUDIO_RATE)
                putInt(0)
                putShort(0x55c4) // language und
                skip(2)
            }
            box("hdlr") {
                skip(8)
                putInt(fourCC(if (video) "vide" else "soun"))
                skip(13)
            }
            box("minf") {
                if (video) box("vmhd") {
                    putInt(1)
                    skip(8)
                } else box("smhd") { skip(8) }
                box("dinf") {
                    box("dref") {
                        putInt(0)
                        putInt(1)
                        box("url ") { putInt(1) }
                    }
                }
                box("stbl") {
                    box("stsd") {
                        putInt(0)
                        putInt(1)
                        entry()
                    }
                    // Sample tables stay empty in init. Each fragment describes its own data.
                    box("stts") { skip(8) }
                    box("stsc") { skip(8) }
                    box("stsz") { skip(12) }
                    box("stco") { skip(8) }
                }
            }
        }
    }
}

private fun ByteBuffer.avcEntry(width: Int, height: Int, avc: AvcConfig) {
    box("avc1") {
        skip(6)
        putShort(1)
        skip(16)
        putShort(width.toShort())
        putShort(height.toShort())
        putInt(72 shl 16)
        putInt(72 shl 16)
        skip(4)
        putShort(1)
        skip(32)
        putShort(24)
        putShort(-1)
        box("avcC") {
            put(1)
            put(avc.sps, 1, 3) // profile, compatibility and level
            put(0xff.toByte()) // four-byte NAL lengths
            put(0xe1.toByte()) // one sequence parameter set
            putShort(avc.sps.size.toShort())
            put(avc.sps)
            put(1)
            putShort(avc.pps.size.toShort())
            put(avc.pps)
        }
    }
}

private fun ByteBuffer.aacEntry(asc: ByteArray) {
    box("mp4a") {
        skip(6)
        putShort(1)
        skip(8)
        putShort(1) // mono
        putShort(16)
        skip(4)
        putInt(AUDIO_RATE shl 16)
        box("esds") {
            putInt(0)
            put(3) // ES descriptor
            put((23 + asc.size).toByte())
            putShort(AUDIO.toShort())
            put(0)
            put(4) // decoder config, MPEG-4 audio
            put((13 + 2 + asc.size).toByte())
            put(0x40)
            put(0x15)
            skip(3)
            putInt(0)
            putInt(96_000)
            put(5) // AudioSpecificConfig
            put(asc.size.toByte())
            put(asc)
            put(byteArrayOf(6, 1, 2)) // SL config
        }
    }
}

private fun ByteBuffer.identityMatrix() = trackMatrix(0, 0, 0)

// ISO BMFF tkhd: rotate clockwise, then move the bounding box back to (0, 0).
private fun ByteBuffer.trackMatrix(rotation: Int, width: Int, height: Int) {
    val matrix = when (rotation) {
        0 -> intArrayOf(1, 0, 0, 0, 1, 0, 0, 0)
        90 -> intArrayOf(0, 1, 0, -1, 0, 0, height, 0)
        180 -> intArrayOf(-1, 0, 0, 0, -1, 0, width, height)
        270 -> intArrayOf(0, -1, 0, 1, 0, 0, 0, width)
        else -> error("Invalid camera rotation")
    }
    matrix.forEach { putInt(it shl 16) }
    putInt(1 shl 30)
}

private fun ByteBuffer.skip(bytes: Int) {
    position(position() + bytes)
}

private fun fourCC(type: String) = (type[0].code shl 24) or (type[1].code shl 16) or
    (type[2].code shl 8) or type[3].code

private inline fun ByteBuffer.box(type: String, write: ByteBuffer.() -> Unit) {
    val start = position()
    putInt(0)
    putInt(fourCC(type))
    write()
    putInt(start, position() - start)
}

private fun ByteArray.startCode(i: Int): Int {
    if (i + 2 >= size || this[i] != 0.toByte() || this[i + 1] != 0.toByte()) return 0
    if (this[i + 2] == 1.toByte()) return 3
    return if (i + 3 < size && this[i + 2] == 0.toByte() && this[i + 3] == 1.toByte()) 4 else 0
}

private fun ByteArray.withoutStartCode() = copyOfRange(startCode(0), size)

/** MediaCodec emits Annex B. MP4 needs the size of every NAL, including multi-slice frames. */
private fun avcSample(data: ByteArray): ByteArray {
    val units = mutableListOf<IntRange>()
    var start = data.startCode(0)
    var i = start
    while (i < data.size) {
        val prefix = data.startCode(i)
        if (prefix == 0) {
            i++
        } else {
            units.add(start until i)
            i += prefix
            start = i
        }
    }
    units.add(start until data.size)
    val sample = ByteBuffer.allocate(units.sumOf { 4 + it.last - it.first + 1 })
    for (unit in units) {
        val length = unit.last - unit.first + 1
        sample.putInt(length)
        sample.put(data, unit.first, length)
    }
    return sample.array()
}

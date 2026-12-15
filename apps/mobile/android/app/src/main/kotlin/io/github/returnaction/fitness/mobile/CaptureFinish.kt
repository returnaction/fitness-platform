package io.github.returnaction.fitness.mobile

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.UUID

internal class IncompleteCapture : Exception()

/** The intent alone cannot prove that the codecs drained and the last part reached disk. */
internal class CaptureFinish(private val queue: CapturePartQueue) {
    fun intend(prompt: UUID, settings: Map<*, *>) {
        queue.saveRecord("intent") {
            writeUTF(prompt.toString())
            writeUTF(UUID.randomUUID().toString())
            writeInt(settings.size)
            for ((name, value) in settings) {
                writeUTF(name as String)
                writeLong((value as Number).toLong())
            }
        }
    }

    fun close(mediaCount: Int) {
        check(mediaCount > 0)
        queue.saveRecord("closed") {
            writeInt(mediaCount)
            write(queue.closeDigest())
        }
    }

    private class Closed(
        val count: Int,
        val prompt: UUID,
        val key: String,
        val settings: Map<String, Long>,
    )

    private fun closed(): Closed? {
        if (!queue.hasClosedRecording()) return null
        val count = queue.readRecord("closed") {
            val count = readInt()
            if (!queue.matches(count, ByteArray(32).also(::readFully))) throw IncompleteCapture()
            count
        } ?: throw IncompleteCapture()
        return queue.readRecord("intent") {
            val prompt = UUID.fromString(readUTF())
            val key = readUTF()
            val settings = buildMap { repeat(readInt()) { put(readUTF(), readLong()) } }
            Closed(count, prompt, key, settings)
        } ?: throw IncompleteCapture()
    }

    fun state(): Map<String, Any?>? {
        val capture = closed() ?: return null
        return capture.settings + mapOf(
            "lastAcceptedAt" to queue.lastAcceptedAt(),
            "lastAckedPartNumber" to queue.nextNumber() - 1,
            "finishRejected" to rejected(),
        )
    }

    fun reject() = queue.saveRecord("rejected") { writeBoolean(true) }

    private fun rejected() = queue.readRecord("rejected") { readBoolean() } == true

    fun prepare(attempt: UUID, device: UUID, sign: (ByteArray) -> String): Map<String, Any> {
        check(!rejected())
        val capture = closed() ?: throw IncompleteCapture()
        check(queue.nextNumber() == capture.count)
        val manifest = CaptureManifest.fromParts(queue, attempt, device, capture.prompt, capture.count)
        if (manifest.duration > capture.settings.getValue("maxDurationSeconds") * 1000) throw IncompleteCapture()
        val message = manifest.message()
        // The channel serializes calls across engines. Never sign again after a durable publish.
        val signature = queue.readRecord("finish", message.size + 1024) {
            check(readUTF() == capture.key)
            check(ByteArray(message.size).also(::readFully).contentEquals(message))
            readUTF()
        } ?: sign(message).also { signature ->
            queue.saveRecord("finish") {
                writeUTF(capture.key)
                write(message)
                writeUTF(signature)
            }
        }
        return mapOf("key" to capture.key, "manifest" to manifest.fields(), "signature" to signature)
    }
}

internal class CaptureManifest(
    private val attempt: UUID,
    private val device: UUID,
    private val prompt: UUID,
    val duration: Long,
    private val size: Long,
    private val hashes: List<ByteArray>,
) {
    companion object {
        fun fromParts(
            queue: CapturePartQueue,
            attempt: UUID,
            device: UUID,
            prompt: UUID,
            mediaCount: Int,
        ): CaptureManifest {
            val hashes = mutableListOf<ByteArray>()
            var duration = 0L
            var size = 0L
            for (number in -1 until mediaCount) {
                val part = queue.description(number) ?: throw IncompleteCapture()
                val previous = hashes.lastOrNull()
                if (previous?.let(CaptureCommitment.base64::encode) != part["previousCommitmentHash"]) {
                    throw IncompleteCapture()
                }
                val bytes = part["sizeBytes"] as Long
                val ms = part["durationMs"] as Int
                val digest = CaptureCommitment.base64.decode(part["sha256"] as String)
                val message = CaptureCommitment.message(attempt, device, number, bytes, ms, digest, previous)
                hashes.add(CaptureCommitment.hash(message))
                duration += ms
                size += bytes
            }
            return CaptureManifest(attempt, device, prompt, duration, size, hashes)
        }
    }

    fun message(): ByteArray {
        val data = ByteArrayOutputStream()
        DataOutputStream(data).use { out ->
            out.writeBytes("VIDEO_PROOF_FINISH_V1")
            for (id in listOf(attempt, device, prompt)) {
                out.writeLong(id.mostSignificantBits)
                out.writeLong(id.leastSignificantBits)
            }
            out.writeInt(hashes.size - 1)
            out.writeLong(duration)
            out.writeLong(size)
            out.write(hashes.last())
            out.writeInt(hashes.size)
            hashes.forEachIndexed { index, hash ->
                out.writeInt(index - 1)
                out.write(hash)
            }
        }
        return data.toByteArray()
    }

    fun fields(): Map<String, Any> = mapOf(
        "attemptId" to attempt.toString(),
        "deviceId" to device.toString(),
        "finalPromptId" to prompt.toString(),
        "mediaPartCount" to hashes.size - 1,
        "totalDurationMs" to duration,
        "totalBytes" to size,
        "lastCommitmentHash" to CaptureCommitment.base64.encode(hashes.last()),
        "parts" to hashes.mapIndexed { index, hash ->
            mapOf("partNumber" to index - 1, "commitmentHash" to CaptureCommitment.base64.encode(hash))
        },
    )
}

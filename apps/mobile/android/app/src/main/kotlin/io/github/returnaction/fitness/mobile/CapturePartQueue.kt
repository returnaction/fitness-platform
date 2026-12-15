package io.github.returnaction.fitness.mobile

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class CapturePartQueue(
    private val directory: File,
    private val replace: (File, File) -> Boolean = File::renameTo,
    private val key: () -> SecretKey,
) {
    private companion object {
        // Capture and delivery open separate handles to the same attempt.
        val writing = ConcurrentHashMap<File, Int>()
        val encoders = mutableSetOf<File>()
    }

    fun withEncoder(encode: () -> Unit) {
        synchronized(encoders) { check(encoders.add(directory)) }
        try {
            encode()
        } finally {
            synchronized(encoders) { encoders.remove(directory) }
        }
    }

    // Another FlutterEngine can scan the directory while the last codec buffers are still draining.
    fun hasClosedRecording(): Boolean = synchronized(encoders) {
        check(directory !in encoders)
        val closed = File(directory, "closed").isFile
        if (!closed && File(directory, "intent").exists()) throw IncompleteCapture()
        closed
    }

    fun publishPart(number: Int, write: () -> Unit) {
        writing[directory] = number
        try {
            write()
        } finally {
            writing.remove(directory)
        }
    }

    private val cursor = File(directory, "next")
    private fun part(number: Int) = File(directory, "$number.part")
    fun hasPart(number: Int) = part(number).isFile
    // The encoder writes every part in order using a single queue handle.
    private val encryptedParts by lazy { MessageDigest.getInstance("SHA-256") }

    fun nextNumber(): Int = readRecord("ack") { readInt() }
        ?: if (cursor.exists()) cursor.readText().toInt() else -1

    fun lastAcceptedAt(): String? = readRecord("ack") {
        readInt()
        readUTF().ifEmpty { null }
    }

    fun saveRecord(name: String, write: DataOutputStream.() -> Unit) {
        val data = ByteArrayOutputStream()
        DataOutputStream(data).use(write)
        File(directory, name).publish { encrypt(name, data.toByteArray()) }
    }

    fun <T> readRecord(name: String, limit: Int = 1024, read: DataInputStream.() -> T): T? {
        val file = File(directory, name)
        if (!file.exists()) return null
        val bytes = try {
            DataInputStream(file.inputStream()).use {
                val data = it.decrypt(name, limit)
                if (it.read() != -1) throw IncompleteCapture()
                data
            }
        } catch (_: EOFException) {
            throw IncompleteCapture()
        } catch (_: AEADBadTagException) {
            throw IncompleteCapture()
        }
        return DataInputStream(bytes.inputStream()).use(read)
    }

    fun closeDigest(): ByteArray = encryptedParts.digest()

    fun abortReason() = readRecord("abort") { readUTF() }

    fun saveAbort(reason: String): String = abortReason() ?: reason.also {
        saveRecord("abort") { writeUTF(reason) }
    }

    // Verify the exact encrypted files, including both GCM tags, without decrypting the entire video.
    fun matches(count: Int, expected: ByteArray): Boolean {
        if (latestNumber() != count - 1) return false
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        for (number in -1 until count) {
            val file = part(number)
            if (!file.isFile) return false
            file.inputStream().use { input ->
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                }
            }
        }
        return digest.digest().contentEquals(expected)
    }

    // Keep the original signing identity reachable if the task disappears or the device is re-registered.
    fun saveOrigin(task: String, registration: String, device: String) {
        val data = ByteArrayOutputStream()
        DataOutputStream(data).use {
            it.writeUTF(task)
            it.writeUTF(registration)
            it.writeUTF(device)
        }
        File(directory, "origin").publish { encrypt("origin", data.toByteArray()) }
    }

    fun origin(): Map<String, String> {
        val data = DataInputStream(File(directory, "origin").inputStream()).use { it.decrypt("origin") }
        return DataInputStream(data.inputStream()).use {
            mapOf("taskId" to it.readUTF(), "registrationChallengeId" to it.readUTF(), "deviceId" to it.readUTF(),
                "attemptId" to directory.name)
        }
    }

    fun latestNumber(): Int {
        // A part already being signed at reconnect cannot establish freshness.
        writing[directory]?.let { return it }
        if (!directory.exists()) return -2
        return checkNotNull(directory.list()).mapNotNull { name ->
            if (name.endsWith(".part")) name.removeSuffix(".part").toInt() else null
        }.maxOrNull() ?: -2
    }

    // Два независимых блока GCM в одном файле. Для повторного POST читаем только описание.
    fun save(
        number: Int,
        durationMs: Int,
        bytes: ByteArray,
        digest: ByteArray,
        previous: ByteArray?,
        signature: String,
    ) {
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use {
            it.writeLong(bytes.size.toLong())
            it.writeInt(durationMs)
            it.write(digest)
            if (previous != null) it.write(previous)
            it.writeUTF(signature)
        }
        part(number).publish(encryptedParts) {
            encrypt("description:$number", header.toByteArray())
            encrypt("media:$number", bytes)
        }
    }

    fun next(): Map<String, Any?>? = description(nextNumber())

    fun media(number: Int): ByteArray = try {
        DataInputStream(part(number).inputStream()).use { input ->
            val header = input.decrypt("description:$number")
            val description = DataInputStream(header.inputStream())
            val size = Math.toIntExact(description.readLong())
            description.readInt() // duration
            val hash = ByteArray(32).also(description::readFully)
            val bytes = input.decrypt("media:$number", Math.addExact(size, 16))
            if (input.read() != -1 || bytes.size != size || !CaptureCommitment.hash(bytes).contentEquals(hash)) {
                throw IncompleteCapture()
            }
            bytes
        }
    } catch (_: AEADBadTagException) {
        throw IncompleteCapture()
    } catch (_: EOFException) {
        throw IncompleteCapture()
    }

    fun removeConfirmed(number: Int) {
        val file = part(number)
        if (file.exists() && !file.delete()) throw IOException("Could not remove confirmed part")
    }

    // Publish the authenticated result first. A restart during cleanup must not resume PUTs.
    // Flutter acknowledges the notice with deleteParts, which also removes origin and the key.
    fun failureRecorded() = File(directory, "uploadFailure").isFile

    fun saveUploadFailure(code: String) {
        require(code in setOf(
            "INTEGRITY_CHECK_FAILED", "UPLOAD_DEADLINE_PASSED",
            "TASK_NOT_FOUND", "TASK_UNAVAILABLE", "TASK_DEADLINE_PASSED",
        ))
        // GET 11 can arrive after Flutter has already acknowledged the worker's GET 14.
        if (!File(directory, "origin").isFile || uploadFailureCode() != null) return
        saveRecord("uploadFailure") { writeUTF(code) }
        removeFailedUploadData()
    }

    fun uploadFailureCode(): String? = readRecord("uploadFailure") { readUTF() }?.also {
        removeFailedUploadData()
    }

    private fun removeFailedUploadData() {
        val records = directory.listFiles() ?: throw IOException("Could not list failed upload")
        for (file in records) {
            if (file.name == "origin" || file.name == "uploadFailure") continue
            if (!file.delete() && file.exists()) throw IOException("Could not remove failed upload data")
        }
    }

    fun description(number: Int): Map<String, Any?>? {
        val file = part(number)
        if (!file.exists()) return null
        val header = DataInputStream(file.inputStream()).use { it.decrypt("description:$number") }
        val codec = CaptureCommitment.base64
        return DataInputStream(header.inputStream()).use {
            fun hash() = codec.encode(ByteArray(32).also(it::readFully))
            mapOf(
                "partNumber" to number,
                "sizeBytes" to it.readLong(),
                "durationMs" to it.readInt(),
                "sha256" to hash(),
                "previousCommitmentHash" to if (number == -1) null else hash(),
                "signature" to it.readUTF(),
            )
        }
    }

    fun acknowledge(number: Int, receivedAt: String = "") {
        check(number == nextNumber() && part(number).isFile)
        saveRecord("ack") {
            writeInt(number + 1)
            writeUTF(receivedAt)
        }
    }

    fun rewind(number: Int) {
        check(number in -1..nextNumber() && part(number).isFile)
        saveRecord("ack") {
            writeInt(number)
            writeUTF("")
        }
    }

    private fun DataOutputStream.encrypt(label: String, data: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // Провайдер Android Keystore выбирает новый случайный IV при каждом init.
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(label.toByteArray())
        val encrypted = cipher.doFinal(data)
        writeInt(encrypted.size)
        write(cipher.iv)
        write(encrypted)
    }

    private fun DataInputStream.decrypt(label: String, limit: Int = 1024): ByteArray {
        val size = readInt()
        // Заголовок с двумя хешами и DER-подписью меньше 1 КиБ. Не выделяем память по повреждённой длине.
        if (size !in 1..limit) throw IncompleteCapture()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, ByteArray(12).also(::readFully)))
        cipher.updateAAD(label.toByteArray())
        return cipher.doFinal(ByteArray(size).also(::readFully))
    }

    // До rename ни незаконченная часть, ни новое положение очереди не видны читателю.
    private fun File.publish(digest: MessageDigest? = null, block: DataOutputStream.() -> Unit) {
        val pending = File(parentFile, "$name.pending")
        pending.outputStream().use {
            DataOutputStream(if (digest == null) it else DigestOutputStream(it, digest)).block()
            it.fd.sync()
        }
        if (!replace(pending, this)) throw IOException("Could not publish capture data")
    }
}

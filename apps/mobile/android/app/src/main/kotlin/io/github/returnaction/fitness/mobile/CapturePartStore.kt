package io.github.returnaction.fitness.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

// Только для нового захвата. При восстановлении открываем очередь, не создавая ключ и не возобновляя съёмку.
internal class CapturePartStore(context: Context, args: Map<*, *>) {
    private val account = args["accountId"] as String
    private val registration = UUID.fromString(args["registrationChallengeId"] as String)
    private val attempt = UUID.fromString(args["attemptId"] as String)
    private val device = UUID.fromString(args["deviceId"] as String)
    private val settings = args["captureSettings"] as Map<*, *>
    private val queue = CaptureFiles(context, args).create(attempt)
    private val finish = CaptureFinish(queue)
    private var nextNumber = -1
    private var previous: ByteArray? = null

    fun withEncoder(encode: () -> Unit) = queue.withEncoder(encode)

    fun intendFinish(prompt: UUID) = finish.intend(prompt, settings)

    fun closeRecording() = finish.close(nextNumber)

    fun append(partNumber: Int, durationMs: Int, bytes: ByteArray) = queue.publishPart(partNumber) {
        check(partNumber == nextNumber)
        val limit = if (partNumber == -1) "maxInitSizeBytes" else "maxMediaPartSizeBytes"
        check(bytes.isNotEmpty() && bytes.size <= (settings[limit] as Number).toLong())
        val digest = CaptureCommitment.hash(bytes)
        val message = CaptureCommitment.message(
            attempt, device, partNumber, bytes.size.toLong(), durationMs, digest, previous,
        )
        val signature = DeviceRegistrationKeys.android.signCapture(account, registration, message)
        queue.save(partNumber, durationMs, bytes, digest, previous, signature)
        previous = CaptureCommitment.hash(message)
        nextNumber++
    }
}

private val keys by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

private fun generateStorageKey(alias: String): SecretKey {
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(spec)
        generateKey()
    }
}

// A single encrypted access credential, separate from the per-attempt keys retained on logout.
internal class UploadAccessStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, "upload-access-v1")
    private val alias = "fitness.video.upload.access.v1"

    fun read() = CapturePartQueue(directory) { keys.getKey(alias, null) as SecretKey }
        .readRecord("session", 128 * 1024) { UploadSession(readUTF(), readUTF(), readUTF()) }

    fun write(session: UploadSession) = synchronized(keys) {
        check(directory.isDirectory || directory.mkdir())
        val key = keys.getKey(alias, null) as SecretKey? ?: generateStorageKey(alias)
        CapturePartQueue(directory) { key }.saveRecord("session") {
            writeUTF(session.owner)
            writeUTF(session.baseUrl)
            writeUTF(session.access)
        }
    }

    fun clear() = synchronized(keys) {
        try {
            check(directory.deleteRecursively())
        } finally {
            keys.deleteEntry(alias)
        }
    }
}

internal class CaptureFiles(context: Context, args: Map<*, *>) {
    private val owner = args["accountId"] as String
    private val registration = UUID.fromString(args["registrationChallengeId"] as String)
    private val device = UUID.fromString(args["deviceId"] as String)
    private val task = args["taskId"] as String
    private val scope = CaptureCommitment.base64.encode(
        CaptureCommitment.hash("$owner.$registration.$device.$task".toByteArray()),
    )
    private val root = File(ownerDirectory(context, owner), scope)

    companion object {
        // Flutter can observe COMPLETED or FAILED while the Worker is publishing its last journal.
        private val delivering = mutableSetOf<File>()
        private val deleteAfterDelivery = mutableSetOf<File>()

        private fun ownerDirectory(context: Context, owner: String): File {
            val id = CaptureCommitment.base64.encode(CaptureCommitment.hash(owner.toByteArray()))
            return File(context.noBackupFilesDir, "capture-v1/$id")
        }

        private fun alias(directory: File) = "fitness.video.parts.v1.${directory.parentFile!!.name}.${directory.name}"

        private fun open(directory: File) = CapturePartQueue(directory) {
            keys.getKey(alias(directory), null) as SecretKey
        }

        fun origins(context: Context, owner: String): List<Map<String, String>> {
            val root = ownerDirectory(context, owner)
            if (!root.exists()) return emptyList()
            return root.walkTopDown().maxDepth(3).filter { it.name == "origin" }.mapNotNull { file ->
                // One missing key must not hide other attempts or authorize deletion.
                try {
                    open(checkNotNull(file.parentFile)).origin()
                } catch (_: Exception) {
                    null
                }
            }.toList()
        }
    }

    fun attempts(): List<String> {
        if (!root.exists()) return emptyList()
        return checkNotNull(root.listFiles()).filter { it.isDirectory }.map { it.name }
    }

    fun create(attempt: UUID): CapturePartQueue = synchronized(keys) {
        // Один каталог на попытку исключает повторную генерацию при гонке FlutterEngine.
        val directory = File(root, attempt.toString())
        if (!directory.mkdirs()) throw IOException("Could not create capture directory")
        val alias = alias(directory)
        check(keys.getKey(alias, null) == null)
        val key = generateStorageKey(alias)
        CapturePartQueue(directory) { key }.also {
            it.saveOrigin(task, registration.toString(), device.toString())
        }
    }

    fun open(attempt: UUID) = open(File(root, attempt.toString()))

    fun saveAbort(attempt: UUID, reason: String) = synchronized(keys) {
        // A cancellation can win before the encoder opens the directory.
        val queue = if (File(root, attempt.toString()).exists()) open(attempt) else create(attempt)
        queue.saveAbort(reason)
    }

    fun prepareFinish(attempt: UUID): Map<String, Any> =
        CaptureFinish(open(attempt)).prepare(attempt, device) { bytes ->
            DeviceRegistrationKeys.android.signCapture(owner, registration, bytes)
        }

    fun <T> withDelivery(attempt: UUID, run: (CapturePartQueue) -> T): T? {
        val directory = File(root, attempt.toString())
        synchronized(keys) {
            if (!directory.exists()) return null
            check(delivering.add(directory))
        }
        try {
            return run(open(directory))
        } finally {
            synchronized(keys) {
                delivering.remove(directory)
                if (deleteAfterDelivery.remove(directory)) delete(attempt)
            }
        }
    }

    fun delete(attempt: UUID): Unit = synchronized(keys) {
        val directory = File(root, attempt.toString())
        if (directory in delivering) {
            deleteAfterDelivery.add(directory)
            return
        }
        keys.deleteEntry(alias(directory))
        check(directory.deleteRecursively())
    }
}

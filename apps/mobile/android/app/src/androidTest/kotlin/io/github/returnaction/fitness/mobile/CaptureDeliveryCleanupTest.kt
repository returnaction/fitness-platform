package io.github.returnaction.fitness.mobile

import android.net.ConnectivityManager
import androidx.test.platform.app.InstrumentationRegistry
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyStore
import java.util.UUID

class CaptureDeliveryCleanupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun call(method: String, args: Map<String, String>? = null): Any? {
        var value: Any? = null
        CapturePartsChannel(context).onMethodCall(MethodCall(method, args), object : MethodChannel.Result {
            override fun success(result: Any?) { value = result }
            override fun error(code: String, message: String?, details: Any?) = throw AssertionError(code)
            override fun notImplemented() = throw AssertionError(method)
        })
        return value
    }

    @Test
    fun networkCheckNeedsNoRecordingOrArguments() {
        val network = context.getSystemService(ConnectivityManager::class.java)
        assertEquals(network?.activeNetwork != null, call("hasUploadNetwork"))
    }

    @Test
    fun newChannelCleansOnlyTheFailedAttemptWhenInterruptedAfterReceiptPublication() {
        val owner = UUID.randomUUID().toString()
        val identity = mapOf(
            "accountId" to owner,
            "taskId" to UUID.randomUUID().toString(),
            "deviceId" to UUID.randomUUID().toString(),
            "registrationChallengeId" to UUID.randomUUID().toString(),
        )
        val files = CaptureFiles(context, identity)
        val failed = UUID.randomUUID()
        val other = UUID.randomUUID()
        val bytes = byteArrayOf(1, 2, 3)
        val hash = CaptureCommitment.hash(bytes)
        val code = "INTEGRITY_CHECK_FAILED"
        try {
            val recording = files.create(failed)
            files.create(other).save(-1, 0, bytes, hash, null, "signed")
            recording.save(-1, 0, bytes, hash, null, "signed")
            recording.save(0, 100, bytes, hash, ByteArray(32), "signed")
            recording.saveRecord("submission") { writeUTF(UUID.randomUUID().toString()) }
            // Model a stop between persisting the terminal receipt and removing the media.
            recording.saveRecord("uploadFailure") { writeUTF(code) }
            assertArrayEquals(bytes, recording.media(0))
            val restarted = CaptureFiles(context, identity)
            repeat(2) {
                val attempts = call("storedAttempts", mapOf("accountId" to owner)) as List<*>
                assertEquals(2, attempts.size)
                val receipt = attempts.filterIsInstance<Map<*, *>>().single { it["attemptId"] == failed.toString() }
                assertEquals(code, receipt["uploadFailureCode"])
                assertFalse(restarted.open(failed).hasPart(-1))
                assertFalse(restarted.open(failed).hasPart(0))
                assertArrayEquals(bytes, restarted.open(other).media(-1))
            }
            call("deleteParts", identity + ("attemptId" to failed.toString()))
            assertEquals(listOf(other.toString()), restarted.attempts())
            assertArrayEquals(bytes, restarted.open(other).media(-1))
        } finally {
            files.delete(failed)
            files.delete(other)
        }
    }

    @Test
    fun terminalCleanupWaitsForJournalAndLeavesOtherAttemptUsable() {
        val owner = UUID.randomUUID().toString()
        val files = CaptureFiles(context, mapOf(
            "accountId" to owner,
            "taskId" to UUID.randomUUID().toString(),
            "deviceId" to UUID.randomUUID().toString(),
            "registrationChallengeId" to UUID.randomUUID().toString(),
        ))
        val first = UUID.randomUUID()
        val other = UUID.randomUUID()
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun hasKey(id: UUID) = keys.aliases().asSequence().any { it.endsWith(".$id") }
        try {
            files.create(first)
            files.create(other)
            assertTrue(hasKey(first))
            val saved = files.withDelivery(first) { queue ->
                // Flutter already saw COMPLETED. The Worker can still finish its last write.
                files.delete(first)
                assertTrue(hasKey(first))
                queue.saveRecord("delivery") { writeInt(0) }
                queue.readRecord("delivery") { readInt() }
            }
            assertEquals(0, saved)
            assertFalse(hasKey(first))
            assertTrue(hasKey(other))
            assertEquals(listOf(other.toString()), files.attempts())
            assertEquals(other.toString(), CaptureFiles.origins(context, owner).single()["attemptId"])
            files.delete(other)
            assertFalse(hasKey(other))
            assertTrue(CaptureFiles.origins(context, owner).isEmpty())
        } finally {
            files.delete(first)
            files.delete(other)
        }
    }
}

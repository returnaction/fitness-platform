package io.github.returnaction.fitness.mobile

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyStore
import java.util.UUID

class CaptureDeliveryCleanupTest {
    @Test
    fun terminalCleanupWaitsForJournalAndLeavesOtherAttemptUsable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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

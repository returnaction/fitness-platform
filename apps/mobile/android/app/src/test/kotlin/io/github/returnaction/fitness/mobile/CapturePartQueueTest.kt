package io.github.returnaction.fitness.mobile

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

class CapturePartQueueTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val content = ByteArray(4096) { it.toByte() }
    private val digest = CaptureCommitment.hash(content)

    private fun reopen() = CapturePartQueue(folder.root) { key }

    @Test
    fun lostAbortResponseKeepsFirstReasonAcrossRestarts() {
        assertNull(reopen().abortReason())
        assertEquals("SCREEN_LOCKED", reopen().saveAbort("SCREEN_LOCKED"))
        assertEquals("SCREEN_LOCKED", reopen().saveAbort("APP_BACKGROUNDED"))
        assertEquals("SCREEN_LOCKED", reopen().abortReason())
        assertFalse(File(folder.root, "abort").readBytes().decodeToString().contains("SCREEN_LOCKED"))
    }

    @Test
    fun lostResponseReplaysTheExactRequestAndAcknowledgementKeepsMedia() {
        val queue = reopen()
        queue.save(-1, 0, content, digest, null, "savedSignature")
        val expected = mapOf(
            "partNumber" to -1, "sizeBytes" to content.size.toLong(), "durationMs" to 0,
            "sha256" to CaptureCommitment.base64.encode(digest), "previousCommitmentHash" to null,
            "signature" to "savedSignature",
        )
        assertEquals(expected, reopen().next())
        assertThrows(IllegalStateException::class.java) { queue.acknowledge(0) }
        assertEquals(expected, queue.next())
        queue.acknowledge(-1)
        assertNull(reopen().next())
        assertEquals(-1, reopen().latestNumber())
        val previous = ByteArray(32) { 5 }
        queue.save(0, 1000, content, digest, previous, "secondSignature")
        val restored = checkNotNull(reopen().next())
        assertEquals(0, restored["partNumber"])
        assertEquals(CaptureCommitment.base64.encode(previous), restored["previousCommitmentHash"])
        val ivs = mutableSetOf<List<Byte>>()
        for (number in -1..0) {
            DataInputStream(File(folder.root, "$number.part").inputStream()).use {
                val headerLength = it.readInt()
                assertTrue(ivs.add(it.readNBytes(12).toList()))
                it.skipNBytes(headerLength.toLong())
                val length = it.readInt()
                val iv = it.readNBytes(12)
                assertTrue(ivs.add(iv.toList()))
                val encrypted = it.readNBytes(length)
                assertFalse(content.contentEquals(encrypted.copyOf(content.size)))
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD("media:$number".toByteArray())
                assertArrayEquals(content, cipher.doFinal(encrypted))
            }
        }
    }

    @Test
    fun storedIdentityIsAuthenticatedAndDoesNotAdvanceTheQueue() {
        reopen().saveOrigin("task", "original-registration", "device")
        val origin = reopen().origin()
        assertEquals("original-registration", origin["registrationChallengeId"])
        assertEquals("device", origin["deviceId"])
        assertEquals("task", origin["taskId"])
        assertNull(reopen().next())
        val file = File(folder.root, "origin")
        val bytes = file.readBytes()
        assertFalse(bytes.decodeToString().contains("original-registration"))
        bytes[16] = (bytes[16].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertThrows(AEADBadTagException::class.java) { reopen().origin() }
    }

    @Test
    fun reconnectIncludesFormedPartButDeliveryWaitsForPublication() {
        val writer = reopen()
        writer.save(-1, 0, content, digest, null, "init")
        writer.publishPart(0) {
            val delivery = reopen()
            delivery.acknowledge(-1)
            assertEquals(0, delivery.latestNumber())
            assertNull(delivery.next())
            writer.save(0, 1000, content, digest, digest, "first")
        }
        assertEquals(0, reopen().next()?.get("partNumber"))
    }

    @Test
    fun partialWriteIsInvisibleAndTamperedDescriptionCannotBeSent() {
        val queue = reopen()
        File(folder.root, "-1.part.pending").writeBytes(byteArrayOf(1))
        assertEquals(-2, queue.latestNumber())
        assertNull(queue.next())
        queue.save(-1, 0, content, digest, null, "signature")
        val file = File(folder.root, "-1.part")
        val bytes = file.readBytes()
        bytes[16] = (bytes[16].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertThrows(AEADBadTagException::class.java) { reopen().next() }
    }
}

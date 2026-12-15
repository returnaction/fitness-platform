package io.github.returnaction.fitness.mobile

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.KeyStoreException
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CaptureFinishTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val codec = CaptureCommitment.base64
    private val attempt = UUID.fromString("4da14c91-1794-43c6-aecf-da9eecdd2c66")
    private val device = UUID.fromString("56dc835a-6c77-484b-9169-efb22be9db91")
    private val prompt = UUID.fromString("b74e9652-e72b-43c6-824d-f12dba47bd95")
    private val acceptedAt = "2026-12-13T16:04:20.407Z"

    @Test
    fun finishMatchesOperationNineBytesHashAndSignature() {
        // contracts/examples/video-proof-v1/vectors.json
        val hashes = listOf(
            "Ear3tueUA4aAPq6jRDgYLpKhXvGeM59Fktq-sgd-pPg",
            "uwL6k7fPAHH0b-6r2cVZiBVmid5eJjyasvmYbA31qes",
            "2icD9V2LzF111F7bNtpDUsP7CGx3Ph4yu-gQrPP2xcs",
        ).map { codec.decode(it) }
        val manifest = CaptureManifest(attempt, device, prompt, 18000, 4720000, hashes)
        val message = manifest.message()
        val expected = "VklERU9fUFJPT0ZfRklOSVNIX1YxTaFMkReUQ8auz9qe7N0sZlbcg1psd0hLkWnvsivp25G3TpZS5ytD" +
            "xoJN8S26R72VAAAAAgAAAAAAAEZQAAAAAABIBYDaJwP1XYvMXXXUXts22kNSw_sIbHc-HjK76BCs8_bFywAAAAP_____" +
            "Ear3tueUA4aAPq6jRDgYLpKhXvGeM59Fktq-sgd-pPgAAAAAuwL6k7fPAHH0b-6r2cVZiBVmid5eJjyasvmYbA31" +
            "qesAAAAB2icD9V2LzF111F7bNtpDUsP7CGx3Ph4yu-gQrPP2xcs"
        assertArrayEquals(codec.decode(expected), message)
        assertEquals("nv1rJpQIwevy4zr11fkSax6zP1IauhQ_954KQmKNDnw", codec.encode(CaptureCommitment.hash(message)))
        val spki = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEvBCwHN8aVtFh0uLsCsNd_DM2L4hedjUOtguLcc2U6EM53" +
            "IIAXNk4kbDEUxvftKBtrKir0O5p00dHXHk7oQCq7Q"
        val signature = "MEUCIQCuAP78c3njQPS8DiCJlsvyl1OcHbsxtlakgg9Ne9WqigIgbJ-Z7tFL3jSIR8k3gurKzmXASZlsh9xhMTTRU4RPpDE"
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(codec.decode(spki))))
        verifier.update(message)
        assertTrue(verifier.verify(codec.decode(signature)))
    }

    // Windows renameTo cannot replace the previous cursor atomically as Android does.
    private fun queue() = CapturePartQueue(folder.root, replace = { pending, target ->
        Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    }) { key }
    private fun reopen() = CaptureFinish(queue())

    private fun record(finish: Boolean = true, count: Int = 2) {
        val writer = queue()
        val recording = CaptureFinish(writer)
        var previous: ByteArray? = null
        for (number in -1 until count) {
            if (number == count - 1) recording.intend(prompt, mapOf("maxDurationSeconds" to 600))
            val content = ByteArray(150_000) { (it + number).toByte() }
            val digest = CaptureCommitment.hash(content)
            val ms = if (number == -1) 0 else 500
            writer.save(number, ms, content, digest, previous, "commitment-signature")
            previous = CaptureCommitment.hash(
                CaptureCommitment.message(attempt, device, number, content.size.toLong(), ms, digest, previous),
            )
        }
        if (finish) recording.close(count)
    }

    @Test
    fun intentWithoutCommittedCloseNeverResumesAnIncompleteRecording() {
        assertNull(reopen().state())
        record(finish = false)
        File(folder.root, "closed.pending").writeText("incomplete")
        assertThrows(IncompleteCapture::class.java) { reopen().state() }
        assertThrows(IncompleteCapture::class.java) {
            reopen().prepare(attempt, device) { error("must not sign a partial recording") }
        }
    }

    @Test
    fun backgroundScanDuringDrainCannotAbortAnActiveEncoder() {
        queue().withEncoder {
            record(finish = false)
            assertThrows(IllegalStateException::class.java) { reopen().state() }
        }
        assertThrows(IncompleteCapture::class.java) { reopen().state() }
    }

    @Test
    fun damagedCloseMarkerAndMissingIntentAreNotOrdinaryInterruptions() {
        record()
        val closed = File(folder.root, "closed")
        val original = closed.readBytes()
        closed.writeBytes(original.copyOf(12))
        assertThrows(IncompleteCapture::class.java) { reopen().state() }
        closed.writeBytes(original + byteArrayOf(0))
        assertThrows(IncompleteCapture::class.java) { reopen().state() }
        closed.writeBytes(original)
        val intent = File(folder.root, "intent")
        val encrypted = intent.readBytes()
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        intent.writeBytes(encrypted)
        assertThrows(IncompleteCapture::class.java) { reopen().state() }
        assertTrue(intent.delete())
        assertThrows(IncompleteCapture::class.java) { reopen().state() }
    }

    @Test
    fun unavailableKeysAreNotInterpretedAsCorruptionAndNeverReplaceASavedRequest() {
        record()
        for (number in -1..1) queue().acknowledge(number, acceptedAt)
        val unavailable = CaptureFinish(CapturePartQueue(folder.root) { throw KeyStoreException() })
        assertThrows(KeyStoreException::class.java) { unavailable.state() }
        assertThrows(KeyStoreException::class.java) {
            reopen().prepare(attempt, device) { throw KeyStoreException() }
        }
        assertFalse(File(folder.root, "finish").exists())
        val saved = reopen().prepare(attempt, device) { "saved-signature" }
        assertThrows(KeyStoreException::class.java) {
            unavailable.prepare(attempt, device) { error("must not sign") }
        }
        assertEquals(saved, reopen().prepare(attempt, device) { error("must not sign") })
    }

    @Test
    fun restartAfterCloseDrainsThenReplaysOneDurableRequestEvenAfterResponseLoss() {
        record(count = 40)
        assertEquals(-2, reopen().state()?.get("lastAckedPartNumber"))
        for (number in -1..38) queue().acknowledge(number, acceptedAt)
        val recovered = checkNotNull(reopen().state())
        assertEquals(38, recovered["lastAckedPartNumber"])
        assertEquals(acceptedAt, recovered["lastAcceptedAt"])
        assertEquals(600L, recovered["maxDurationSeconds"])
        assertThrows(IllegalStateException::class.java) {
            reopen().prepare(attempt, device) { error("must drain first") }
        }
        queue().acknowledge(39, acceptedAt)
        val request = reopen().prepare(attempt, device) { "saved-signature" }
        val manifest = request["manifest"] as Map<*, *>
        assertEquals(40, manifest["mediaPartCount"])
        assertEquals(20_000L, manifest["totalDurationMs"])
        assertEquals(6_150_000L, manifest["totalBytes"])
        assertEquals(prompt.toString(), manifest["finalPromptId"])
        val parts = manifest["parts"] as List<*>
        assertEquals((-1..39).toList(), parts.map { (it as Map<*, *>)["partNumber"] })
        assertEquals((parts.last() as Map<*, *>)["commitmentHash"], manifest["lastCommitmentHash"])
        assertEquals(request, reopen().prepare(attempt, device) { error("already signed") })
        val file = File(folder.root, "finish").readBytes().decodeToString()
        assertFalse(file.contains("saved-signature"))
        assertFalse(file.contains(request["key"] as String))
    }

    @Test
    fun permanentFailureStopsResendsWithoutDeletingTheRecording() {
        record()
        for (number in -1..1) queue().acknowledge(number, acceptedAt)
        reopen().prepare(attempt, device) { "saved-signature" }
        reopen().reject()
        assertEquals(true, reopen().state()?.get("finishRejected"))
        assertThrows(IllegalStateException::class.java) {
            reopen().prepare(attempt, device) { error("must not sign again") }
        }
        assertTrue(File(folder.root, "1.part").isFile)
    }

    @Test
    fun truncatedOrMissingLastPartCannotBecomeAShorterValidManifest() {
        record()
        for (number in -1..1) queue().acknowledge(number, acceptedAt)
        val part = File(folder.root, "1.part")
        val original = part.readBytes()
        part.writeBytes(original.copyOf(original.size - 1))
        assertThrows(IncompleteCapture::class.java) { reopen().state() }
        original[original.lastIndex] = (original.last().toInt() xor 1).toByte()
        part.writeBytes(original)
        assertThrows(IncompleteCapture::class.java) {
            reopen().prepare(attempt, device) { error("must not sign") }
        }
        assertTrue(part.delete())
        assertThrows(IncompleteCapture::class.java) { reopen().state() }
    }
}

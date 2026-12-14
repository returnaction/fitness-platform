package io.github.returnaction.fitness.mobile

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID

class CaptureProofTest {
    private val args = mapOf(
        "attemptId" to "4da14c91-1794-43c6-aecf-da9eecdd2c66",
        "promptId" to "a58d180e-8e50-4a8a-846d-f12dba47bd95",
        "deviceId" to "56dc835a-6c77-484b-9169-efb22be9db91",
        "reason" to "USER_CANCELLED",
    )
    private val registration = UUID.randomUUID()

    @Test
    fun signedBytesMatchCaptureCommands() {
        // contracts/examples/video-proof-v1/vectors.json
        val vectors = mapOf(
            "start" to "VklERU9fUFJPT0ZfQ0FQVFVSRV9TVEFSVF9WMU2hTJEXlEPGrs_anuzdLGZW3INabHdIS5Fp77Ir6duR",
            "final-prompt" to "VklERU9fUFJPT0ZfRklOQUxfUFJPTVBUX1YxTaFMkReUQ8auz9qe7N0sZlbcg1psd0hLkWnvsivp25E",
            "complete" to "VklERU9fUFJPT0ZfUFJPTVBUX0NPTVBMRVRFX1YxTaFMkReUQ8auz9qe7N0sZqWNGA6OUEqKhG3xLbpHvZVW3INabHdIS5Fp77Ir6duR",
            "abort" to "VklERU9fUFJPT0ZfQUJPUlRfVjFNoUyRF5RDxq7P2p7s3SxmVtyDWmx3SEuRae-yK-nbkVVTRVJfQ0FOQ0VMTEVE",
            "get" to "VklERU9fUFJPT0ZfUkVRVUVTVF9WMQtW3INabHdIS5Fp77Ir6duRTaFMkReUQ8auz9qe7N0sZuOwxEKY_BwUmvv0yJlvuSQnrkHkZJuTTKSVmRt4UrhV",
        )
        val pair = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }
        val keys = DeviceRegistrationKeys(readKey = { pair.private })
        for ((method, encoded) in vectors) {
            val expected = Base64.getUrlDecoder().decode(encoded)
            val message = CaptureProof.message(method, args)
            assertArrayEquals(method, expected, message)
            val result = keys.signCapture("player", registration, message)
            assertFalse(result.contains('='))
            val signature = Base64.getUrlDecoder().decode(result)
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(pair.public)
            verifier.update(expected)
            assertTrue(verifier.verify(signature))
            verifier.update(CaptureProof.message(method, args + ("deviceId" to UUID.randomUUID().toString())))
            assertFalse(verifier.verify(signature))
        }
    }

    @Test
    fun neverGeneratesOrSubstitutesAnotherRegistration() {
        val alias = RegistrationProof.alias("player", registration)
        val pair = KeyPairGenerator.getInstance("EC").generateKeyPair()
        val keys = DeviceRegistrationKeys(
            readKey = { if (it == alias) pair.private else null },
            generate = { _, _ -> throw AssertionError("Unexpected key generation") },
        )
        val message = CaptureProof.message("start", args)
        assertThrows(IllegalStateException::class.java) { keys.signCapture("other", registration, message) }
        assertThrows(IllegalStateException::class.java) { keys.signCapture("player", UUID.randomUUID(), message) }
    }

    @Test
    fun rejectsUnknownCommandOrArbitraryAbortText() {
        assertThrows(IllegalArgumentException::class.java) { CaptureProof.message("sign", args) }
        assertThrows(IllegalArgumentException::class.java) {
            CaptureProof.message("abort", args + ("reason" to "USER_CANCELLED\n"))
        }
    }
}

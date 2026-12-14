package io.github.returnaction.fitness.mobile

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID

class RegistrationProofTest {
    // contracts/examples/video-proof-v1/vectors.json, операция 3
    private val id = UUID.fromString("c88be017-4990-44bf-9804-948392df2e6e")
    private val decoder = Base64.getUrlDecoder()
    private val challenge = decoder.decode("u8T3kL9mR2wQ7xN4pZ6vH1sD5aF0jB8cE3gY7nK2qWs")

    @Test
    fun exactBytesOfOperationThree() {
        val spki = decoder.decode(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEvBCwHN8aVtFh0uLsCsNd_DM2L4hedjUOtguLcc2U6EM53IIAXNk4kbDEUxvftKBtrKir0O5p00dHXHk7oQCq7Q",
        )
        val expected = decoder.decode(
            "VklERU9fUFJPT0ZfREVWSUNFX1JFR0lTVFJBVElPTl9WMciL4BdJkES_mASUg5LfLm67xPeQv2ZHbBDvE3ilnq8fWwPloXSMHxwTeBjucrapa-YeUL6jlCCUW8NuV5pmivNrpczmKR_0zOEZoVOhI6qv",
        )
        assertArrayEquals(expected, RegistrationProof.message(id, challenge, spki))
    }

    @Test
    fun scopedToAccountAndChallenge() {
        val alias = RegistrationProof.alias("boris", id)
        assertTrue(alias.startsWith("fitness.video.registration.v1."))
        assertFalse(alias.contains("boris"))
        assertEquals(alias, RegistrationProof.alias("boris", id))
        assertNotEquals(alias, RegistrationProof.alias("anna", id))
        assertNotEquals(alias, RegistrationProof.alias("boris", UUID.randomUUID()))
    }

    @Test
    fun javaVerifierAcceptsDerSignatureOnlyForOriginalData() {
        val pair = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }
        val leaf = EncodedCertificate(pair.public, byteArrayOf(-5, -1))
        val root = EncodedCertificate(pair.public, byteArrayOf(1))
        val proof = RegistrationProof.prepare(id, challenge, pair.private, arrayOf(leaf, root))
        assertEquals(setOf("certificateChain", "signature"), proof.keys)
        assertEquals(listOf("-_8", "AQ"), proof["certificateChain"])
        val encoded = proof["signature"] as String
        assertTrue(encoded.matches(Regex("[A-Za-z0-9_-]+")))
        val signature = decoder.decode(encoded)
        val message = RegistrationProof.message(id, challenge, pair.public.encoded)
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(pair.public)
        verifier.update(message)
        assertTrue(verifier.verify(signature))
        message[0]++
        verifier.update(message)
        assertFalse(verifier.verify(signature))
    }

    @Test
    fun invalidChainIsNeverSigned() {
        val pair = KeyPairGenerator.getInstance("EC").generateKeyPair()
        val entry = EncodedCertificate(pair.public, byteArrayOf(1))
        val empty = EncodedCertificate(pair.public, byteArrayOf())
        for (chain in listOf(emptyArray<Certificate>(), Array<Certificate>(11) { entry }, arrayOf<Certificate>(empty))) {
            assertThrows(IllegalStateException::class.java) {
                RegistrationProof.prepare(id, challenge, pair.private, chain)
            }
        }
    }

    // JVM проверяет порядок и кодирование. Настоящие X.509 проверяет androidTest.
    private class EncodedCertificate(private val key: PublicKey, private val bytes: ByteArray) : Certificate("X.509") {
        override fun getEncoded() = bytes
        override fun getPublicKey() = key
        override fun verify(key: PublicKey) = error("Unexpected verification")
        override fun verify(key: PublicKey, sigProvider: String) = error("Unexpected verification")
        override fun toString() = "Synthetic certificate"
    }
}

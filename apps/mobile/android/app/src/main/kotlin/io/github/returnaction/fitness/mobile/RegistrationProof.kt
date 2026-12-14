package io.github.returnaction.fitness.mobile

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.Certificate
import java.util.UUID
import kotlin.io.encoding.Base64

internal object RegistrationProof {
    private val prefix = "VIDEO_PROOF_DEVICE_REGISTRATION_V1".toByteArray(Charsets.US_ASCII)
    private val base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun alias(accountId: String, challengeId: UUID): String {
        val owner = base64Url.encode(sha256(accountId.toByteArray()))
        return "fitness.video.registration.v1.$owner.$challengeId"
    }

    // TVP1, операция 3. ByteBuffer записывает обе половины UUID в сетевом порядке.
    fun message(id: UUID, challenge: ByteArray, spki: ByteArray): ByteArray =
        ByteBuffer.allocate(prefix.size + 16 + challenge.size + 32)
            .put(prefix)
            .putLong(id.mostSignificantBits)
            .putLong(id.leastSignificantBits)
            .put(challenge)
            .put(sha256(spki))
            .array()

    fun signer(key: PrivateKey): Signature =
        Signature.getInstance("SHA256withECDSA").apply { initSign(key) }

    fun prepare(id: UUID, challenge: ByteArray, key: PrivateKey, chain: Array<Certificate>): Map<String, Any> {
        check(chain.size in 1..10)
        val certificates = chain.map {
            val der = it.encoded
            check(der.isNotEmpty())
            base64Url.encode(der)
        }
        val signature = signer(key).run {
            update(message(id, challenge, chain.first().publicKey.encoded))
            sign()
        }
        return mapOf(
            "certificateChain" to certificates,
            "signature" to base64Url.encode(signature),
        )
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
}

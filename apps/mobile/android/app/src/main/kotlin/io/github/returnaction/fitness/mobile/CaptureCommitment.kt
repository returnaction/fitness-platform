package io.github.returnaction.fitness.mobile

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import kotlin.io.encoding.Base64

internal object CaptureCommitment {
    private val prefix = "VIDEO_PROOF_COMMITMENT_V1".toByteArray(Charsets.US_ASCII)
    val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun hash(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    // Операция 7. SHA-256 для цепочки вычисляется по тем же байтам, без DER-подписи.
    fun message(
        attempt: UUID,
        device: UUID,
        partNumber: Int,
        sizeBytes: Long,
        durationMs: Int,
        digest: ByteArray,
        previous: ByteArray?,
    ): ByteArray {
        val size = prefix.size + 16 + 16 + 4 + 8 + 4 + 32 + 1 + (previous?.size ?: 0)
        return ByteBuffer.allocate(size).apply {
            put(prefix)
            putLong(attempt.mostSignificantBits).putLong(attempt.leastSignificantBits)
            putLong(device.mostSignificantBits).putLong(device.leastSignificantBits)
            putInt(partNumber).putLong(sizeBytes).putInt(durationMs).put(digest)
            if (previous == null) put(0) else put(1).put(previous)
        }.array()
    }
}

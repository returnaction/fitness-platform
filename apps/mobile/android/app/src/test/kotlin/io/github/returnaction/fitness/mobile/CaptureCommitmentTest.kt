package io.github.returnaction.fitness.mobile

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.util.Base64
import java.util.UUID

class CaptureCommitmentTest {
    @Test
    fun initAndFirstMediaMatchTheSharedTvp1Vectors() {
        // contracts/examples/video-proof-v1/vectors.json, операция 7.
        val attempt = UUID.fromString("4da14c91-1794-43c6-aecf-da9eecdd2c66")
        val device = UUID.fromString("56dc835a-6c77-484b-9169-efb22be9db91")
        val decoder = Base64.getUrlDecoder()
        val init = CaptureCommitment.message(
            attempt, device, -1, 20_000L, 0,
            decoder.decode("KLT0Gn8-5tjMhycttuCcbTVmVR_U0YcCsEGiFlgnKoU"), null,
        )
        assertArrayEquals(
            decoder.decode(
                "VklERU9fUFJPT0ZfQ09NTUlUTUVOVF9WMU2hTJEXlEPGrs_anuzdLGZW3INabHdIS5Fp77Ir6duR__" +
                "___wAAAAAAAE4gAAAAACi09Bp_PubYzIcnLbbgnG01ZlUf1NGHArBBohZYJyqFAA",
            ),
            init,
        )
        val previous = CaptureCommitment.hash(init)
        assertArrayEquals(decoder.decode("Ear3tueUA4aAPq6jRDgYLpKhXvGeM59Fktq-sgd-pPg"), previous)
        val media = CaptureCommitment.message(
            attempt, device, 0, 2_350_000L, 10_000,
            decoder.decode("6xAPej9qRx45m3nfKzgtumpS1JdHbMGUIdAyIXqTR2c"), previous,
        )
        assertArrayEquals(
            decoder.decode(
                "VklERU9fUFJPT0ZfQ09NTUlUTUVOVF9WMU2hTJEXlEPGrs_anuzdLGZW3INabHdIS5Fp77Ir6duRAA" +
                "AAAAAAAAAAI9uwAAAnEOsQD3o_akceOZt53ys4LbpqUtSXR2zBlCHQMiF6k0dnARGq97bnlAOGgD6u" +
                "o0Q4GC6SoV7xnjOfRZLavrIHfqT4",
            ),
            media,
        )
        assertArrayEquals(decoder.decode("uwL6k7fPAHH0b-6r2cVZiBVmid5eJjyasvmYbA31qes"), CaptureCommitment.hash(media))
    }
}

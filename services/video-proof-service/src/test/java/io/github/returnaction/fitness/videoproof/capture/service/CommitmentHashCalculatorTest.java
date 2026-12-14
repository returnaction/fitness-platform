package io.github.returnaction.fitness.videoproof.capture.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Эталоны операции 7 из contracts/examples/video-proof-v1/vectors.json, общие с Kotlin. */
class CommitmentHashCalculatorTest {
    private static final UUID ATTEMPT = UUID.fromString("4da14c91-1794-43c6-aecf-da9eecdd2c66");
    private static final UUID DEVICE = UUID.fromString("56dc835a-6c77-484b-9169-efb22be9db91");
    private static final Base64.Decoder URL = Base64.getUrlDecoder();

    @Test
    void matchesInitAndFirstMediaBytesAndHashes() {
        byte[] init = CommitmentHashCalculator.signingBytes(ATTEMPT, DEVICE, -1, 20000, 0,
            URL.decode("KLT0Gn8-5tjMhycttuCcbTVmVR_U0YcCsEGiFlgnKoU"), null);
        assertThat(init).isEqualTo(URL.decode(
            "VklERU9fUFJPT0ZfQ09NTUlUTUVOVF9WMU2hTJEXlEPGrs_anuzdLGZW3INabHdIS5Fp77Ir6duR"
                + "_____wAAAAAAAE4gAAAAACi09Bp_PubYzIcnLbbgnG01ZlUf1NGHArBBohZYJyqFAA"));
        byte[] previous = CommitmentHashCalculator.hash(init);
        assertThat(previous).isEqualTo(URL.decode("Ear3tueUA4aAPq6jRDgYLpKhXvGeM59Fktq-sgd-pPg"));
        byte[] media = CommitmentHashCalculator.signingBytes(ATTEMPT, DEVICE, 0, 2350000, 10000,
            URL.decode("6xAPej9qRx45m3nfKzgtumpS1JdHbMGUIdAyIXqTR2c"), previous);
        assertThat(media).isEqualTo(URL.decode(
            "VklERU9fUFJPT0ZfQ09NTUlUTUVOVF9WMU2hTJEXlEPGrs_anuzdLGZW3INabHdIS5Fp77Ir6duR"
                + "AAAAAAAAAAAAI9uwAAAnEOsQD3o_akceOZt53ys4LbpqUtSXR2zBlCHQMiF6k0dnARGq97bnlAOGgD6uo0Q4GC6SoV7xnjOfRZLavrIHfqT4"));
        assertThat(CommitmentHashCalculator.hash(media))
            .isEqualTo(URL.decode("uwL6k7fPAHH0b-6r2cVZiBVmid5eJjyasvmYbA31qes"));
    }
}

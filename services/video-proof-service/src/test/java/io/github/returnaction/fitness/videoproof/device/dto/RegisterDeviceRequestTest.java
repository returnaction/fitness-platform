package io.github.returnaction.fitness.videoproof.device.dto;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_REQUEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Проверяет границу Base64URL отдельно от формата DER и подписи. */
class RegisterDeviceRequestTest {

    @Test
    void decodesUrlAlphabetInOrderWithoutExposingFields() {
        UUID id = UUID.randomUUID();
        RegisterDeviceRequest request = new RegisterDeviceRequest(id, List.of("-_8", "AA"), "AQI");
        assertThat(request.decodedChain()).containsExactly(new byte[] {-5, -1}, new byte[] {0});
        assertThat(request.decodedSignature()).containsExactly(1, 2);
        assertThat(request.toString()).doesNotContain(id.toString(), "-_8", "AA", "AQI");
    }

    @Test
    void keepsCertificateOrderIndependentOfCaller() {
        List<String> chain = new ArrayList<>(List.of("AA", "AQI"));
        RegisterDeviceRequest request = new RegisterDeviceRequest(UUID.randomUUID(), chain, "AA");
        chain.clear();
        assertThat(request.certificateChain()).containsExactly("AA", "AQI");
        assertThrows(UnsupportedOperationException.class, () -> request.certificateChain().clear());
    }

    @Test
    void jdkAcceptsPaddingAndUnusedBits() {
        Base64.Decoder decoder = Base64.getUrlDecoder();
        assertThat(decoder.decode("AA==")).isEqualTo(decoder.decode("AA"));
        assertThat(decoder.decode("AB")).isEqualTo(decoder.decode("AA"));
        assertThat(decoder.decode("AAB")).isEqualTo(decoder.decode("AAA"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"AA==", "AB", "AAB", "A", "+/8", "A A"})
    void rejectsInvalidEncodingInEitherField(String value) {
        UUID id = UUID.randomUUID();
        RegisterDeviceRequest badSignature = new RegisterDeviceRequest(id, List.of("AA"), value);
        RegisterDeviceRequest badChain = new RegisterDeviceRequest(id, List.of("AA", value), "AQI");
        assertThat(assertThrows(DeviceVerificationException.class, badSignature::decodedSignature).reason())
            .isEqualTo(INVALID_REQUEST);
        assertThat(assertThrows(DeviceVerificationException.class, badChain::decodedChain).reason())
            .isEqualTo(INVALID_REQUEST);
    }
}

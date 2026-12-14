package io.github.returnaction.fitness.identity.session.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class RefreshTokenTest {

    @Test
    void parsedTokenMatchesIssuedIdAndHashWithoutExposingTheSecret() {
        var issued = RefreshToken.generate();
        String encoded = issued.encoded();
        var parsed = RefreshToken.parse(encoded);

        assertThat(parsed.id()).isEqualTo(issued.id());
        assertThat(parsed.hash()).isEqualTo(issued.hash());
        assertThat(parsed.toString()).doesNotContain(encoded.substring(37));
    }

    @Test
    void rejectsNonCanonicalUuidOrBase64() {
        String id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
        String secret = "A".repeat(43);
        assertThat(RefreshToken.parse(id + "." + secret)).isNotNull();
        assertThat(RefreshToken.parse(id.toUpperCase(Locale.ROOT) + "." + secret)).isNull();
        assertThat(RefreshToken.parse(id + "." + "A".repeat(42) + "B")).isNull();
    }
}

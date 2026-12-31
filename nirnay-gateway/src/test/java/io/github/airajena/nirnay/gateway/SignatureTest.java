package io.github.airajena.nirnay.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SignatureTest {

    private static final String SECRET = "callback-secret-for-tests-0123456789abc";
    private static final Instant SIGNED_AT = Instant.ofEpochSecond(1_799_555_403);
    private static final byte[] BODY = "{\"messageId\":\"c-1\"}".getBytes(StandardCharsets.UTF_8);
    /** Computed with: printf '%s' '1799555403.{"messageId":"c-1"}' | openssl dgst -sha256 -hmac (secret). */
    private static final String VALID =
            "t=1799555403,v1=7398eb7e46248f848f008a21349f0d388f0ca4e41b0c87e30b2551ba2aebc498";

    @Test
    void acceptsWhatTheBankSigned() {
        assertThat(isValid(VALID, BODY, SECRET, SIGNED_AT)).isTrue();
    }

    @Test
    void acceptsSmallDifferencesBetweenClocksInBothDirections() {
        assertThat(isValid(VALID, BODY, SECRET, SIGNED_AT.plusSeconds(300))).isTrue();
        assertThat(isValid(VALID, BODY, SECRET, SIGNED_AT.minusSeconds(300))).isTrue();
        assertThat(isValid(VALID, BODY, SECRET, SIGNED_AT.plusSeconds(301))).isFalse();
        assertThat(isValid(VALID, BODY, SECRET, SIGNED_AT.minusSeconds(301))).isFalse();
    }

    @Test
    void refusesAnythingElse() {
        byte[] otherBody = "{\"messageId\":\"c-2\"}".getBytes(StandardCharsets.UTF_8);

        assertThat(isValid(VALID, otherBody, SECRET, SIGNED_AT)).isFalse();
        assertThat(isValid(VALID, BODY, SECRET + "x", SIGNED_AT)).isFalse();
        // A new time needs a new signature. Otherwise an old message could be used again.
        assertThat(isValid(VALID.replace("t=1799555403", "t=1799555404"), BODY, SECRET, SIGNED_AT))
                .isFalse();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "t=1,v1=", "t=,v1=00", "v1=00,t=1", "t=99999999999999999999,v1=00"})
    void refusesBrokenHeaders(String header) {
        assertThat(isValid(header, BODY, SECRET, SIGNED_AT)).isFalse();
    }

    private static boolean isValid(String header, byte[] body, String secret, Instant now) {
        return Signature.isValid(header, body, secret, now, Duration.ofMinutes(5));
    }
}

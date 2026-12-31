package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestHashTest {

    @Test
    void keepsFieldsApart() {
        assertThat(RequestHash.of("ab", "c")).isEqualTo(RequestHash.of("ab", "c"));
        assertThat(RequestHash.of("ab", "c")).isNotEqualTo(RequestHash.of("a", "bc"));
        assertThat(RequestHash.of("ab", "c")).isNotEqualTo(RequestHash.of("c", "ab"));
    }
}

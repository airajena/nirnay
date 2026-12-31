package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ValuesTest {

    @Test
    void idsGrowWithTime() {
        UUID early = Ids.next(Instant.parse("2027-01-10T10:00:00.000Z"));
        UUID late = Ids.next(Instant.parse("2027-01-10T10:00:00.001Z"));

        assertThat(early.version()).isEqualTo(7);
        assertThat(early.variant()).isEqualTo(2);
        assertThat(early.toString()).isLessThan(late.toString());
        assertThat(early.getMostSignificantBits() >>> 16)
                .isEqualTo(Instant.parse("2027-01-10T10:00:00Z").toEpochMilli());
    }

    @Test
    void aHashKeepsFieldsApart() {
        assertThat(RequestHash.of("ab", "c")).isEqualTo(RequestHash.of("ab", "c"));
        assertThat(RequestHash.of("ab", "c")).isNotEqualTo(RequestHash.of("a", "bc"));
        assertThat(RequestHash.of("ab", "c")).isNotEqualTo(RequestHash.of("c", "ab"));
    }
}

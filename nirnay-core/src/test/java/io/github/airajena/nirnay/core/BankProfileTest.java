package io.github.airajena.nirnay.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.github.airajena.nirnay.core.BankProfile.FileRange;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class BankProfileTest {

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration SIX_HOURS = Duration.ofHours(6);
    private static final Instant CREATED = Instant.parse("2027-01-10T10:00:00Z");

    private final BankProfile strict = new BankProfile(true, MINUTE, MINUTE, SIX_HOURS);
    private final BankProfile careless = new BankProfile(false, MINUTE, MINUTE, SIX_HOURS);

    @Test
    void notFoundIsProofOnlyAfterExpiryAndMargin() {
        Instant sendBefore = strict.sendBefore(CREATED);

        assertThat(sendBefore).isEqualTo("2027-01-10T10:01:00Z");
        assertThat(strict.provesNotFound(sendBefore, Instant.parse("2027-01-10T10:02:00Z")))
                .isFalse();
        assertThat(strict.provesNotFound(sendBefore, Instant.parse("2027-01-10T10:02:00.001Z")))
                .isTrue();
    }

    @Test
    void notFoundIsNeverProofIfTheBankIgnoresExpiry() {
        Instant muchLater = CREATED.plus(Duration.ofDays(30));

        assertThat(careless.provesNotFound(careless.sendBefore(CREATED), muchLater))
                .isFalse();
    }

    @Test
    void anAttemptCanBeListedOnEveryDayItCouldReachTheBank() {
        // 15:30 in India: six hours later it is still the same day there.
        assertThat(strict.listedIn(CREATED, INDIA))
                .isEqualTo(new FileRange(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 10)));
        // 23:30 in India: it can arrive on the next day.
        assertThat(strict.listedIn(Instant.parse("2027-01-10T18:00:00Z"), INDIA))
                .isEqualTo(new FileRange(LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 11)));
    }

    @Test
    void refusesDurationsThatCannotBeTrue() {
        assertThatIllegalArgumentException().isThrownBy(() -> new BankProfile(true, Duration.ZERO, MINUTE, SIX_HOURS));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new BankProfile(true, MINUTE, MINUTE.negated(), SIX_HOURS));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new BankProfile(true, MINUTE, MINUTE, Duration.ofSeconds(59)));
        assertThat(new BankProfile(true, MINUTE, Duration.ZERO, MINUTE).maxWander())
                .isEqualTo(MINUTE);
    }
}

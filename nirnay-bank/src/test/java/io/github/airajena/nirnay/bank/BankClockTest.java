package io.github.airajena.nirnay.bank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class BankClockTest {

    /** Eleven at night in India. */
    private static final Instant NOW = Instant.parse("2027-01-10T17:30:00Z");

    private static final Instant MIDNIGHT = Instant.parse("2027-01-10T18:30:00Z");
    private static final LocalDate TODAY = LocalDate.of(2027, 1, 10);

    @Test
    void waitsShorterIfItRunsFaster() {
        try (BankClock clock = new BankClock(Clock.systemUTC(), 36_000)) {
            AtomicBoolean rang = new AtomicBoolean();
            clock.after(Duration.ofHours(5), () -> rang.set(true));

            assertThat(clock.planned()).isEqualTo(1);
            await().atMost(Duration.ofSeconds(5)).until(rang::get);
            await().until(() -> clock.planned() == 0);
        }
    }

    @Test
    void anEventThatFailsIsNotLeftOpen() {
        try (BankClock clock = new BankClock(Clock.systemUTC(), 1)) {
            clock.after(Duration.ZERO, () -> {
                throw new IllegalStateException("planted");
            });

            await().until(() -> clock.planned() == 0);
        }
    }

    @Test
    void aDayEndsAtMidnightInIndia() {
        try (BankClock clock = at(NOW)) {
            assertThat(clock.businessDate()).isEqualTo(TODAY);
            assertThat(clock.endOf(TODAY)).isEqualTo(MIDNIGHT);
        }
        try (BankClock clock = at(MIDNIGHT)) {
            assertThat(clock.businessDate()).isEqualTo(TODAY.plusDays(1));
        }
    }

    @Test
    void aDayCanBeClosedEarly() {
        try (BankClock clock = at(NOW)) {
            assertThat(clock.closeDay()).isEqualTo(TODAY);
            assertThat(clock.closeDay()).isEqualTo(TODAY.plusDays(1));

            assertThat(clock.businessDate()).isEqualTo(TODAY.plusDays(2));
            assertThat(clock.endOf(TODAY)).isEqualTo(NOW);
            assertThat(clock.endOf(TODAY.plusDays(1))).isEqualTo(NOW);
            assertThat(clock.endOf(TODAY.plusDays(2))).isEqualTo(MIDNIGHT);
        }
    }

    private static BankClock at(Instant time) {
        return new BankClock(Clock.fixed(time, ZoneOffset.UTC), 1);
    }
}

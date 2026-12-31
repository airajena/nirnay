package io.github.airajena.nirnay.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.gateway.BankHealth.State;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** FR-26: all copies agree whether a bank works. */
class BankHealthTest extends GatewayTest {

    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00Z");

    @Autowired
    private JdbcClient jdbc;

    private final String bank = "BANK_" + UUID.randomUUID();
    private BankHealth health;

    @BeforeEach
    void create() {
        health = new BankHealth(jdbc, outageSettings(bank, 40));
    }

    @Test
    void fiveFailuresInARowMeanDown() {
        failAt(NOW, NOW, NOW, NOW.plusSeconds(1));
        assertThat(health.stateOf(bank, NOW)).isEqualTo(State.WORKING);
        health.answered(bank, NOW);
        failAt(NOW, NOW, NOW, NOW.plusSeconds(1));
        assertThat(health.stateOf(bank, NOW)).isEqualTo(State.WORKING);

        failAt(NOW.plusSeconds(1));
        assertThat(health.stateOf(bank, NOW)).isEqualTo(State.DOWN);
    }

    /** A bank with too many calls refuses some, and works again in the next moment. */
    @Test
    void manyFailuresWithinAMomentAreNoOutage() {
        for (int i = 0; i < 100; i++) {
            failAt(NOW.plusMillis(9 * i));
        }

        assertThat(health.stateOf(bank, NOW)).isEqualTo(State.WEAK);
        health.answered(bank, NOW);
        assertThat(health.stateOf(bank, NOW)).isEqualTo(State.WORKING);
    }

    @Test
    void aBankThatIsBackIsTreatedWithCareForAWhile() {
        goDown();
        Instant back = NOW.plusSeconds(100);

        health.answered(bank, back);

        assertThat(health.stateOf(bank, back.plusSeconds(599))).isEqualTo(State.WEAK);
        assertThat(health.stateOf(bank, back.plusSeconds(601))).isEqualTo(State.WORKING);
    }

    @Test
    void oneProbeEvery30Seconds() {
        assertThat(health.takeProbe(bank, NOW)).isFalse();
        goDown();

        assertThat(health.takeProbe(bank, NOW.plusSeconds(29))).isFalse();
        assertThat(health.takeProbe(bank, NOW.plusSeconds(30))).isTrue();
        assertThat(health.takeProbe(bank, NOW.plusSeconds(59))).isFalse();
        // Calls that were open when the bank went down end later. They must not move the next probe.
        failAt(NOW.plusSeconds(3), NOW.plusSeconds(4));
        assertThat(health.takeProbe(bank, NOW.plusSeconds(60))).isTrue();
    }

    @Test
    void ofManyCopiesOneGetsTheProbe() {
        goDown();
        AtomicInteger allowed = new AtomicInteger();

        try (var threads = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 40; i++) {
                threads.execute(() -> allowed.addAndGet(health.takeProbe(bank, NOW.plusSeconds(30)) ? 1 : 0));
            }
        }

        assertThat(allowed).hasValue(1);
    }

    private void goDown() {
        failAt(NOW.minusSeconds(1), NOW, NOW, NOW, NOW);
    }

    private void failAt(Instant... times) {
        for (Instant time : times) {
            health.failed(bank, time);
        }
    }

    /** Like in production, for a bank that only one test knows. */
    static GatewaySettings outageSettings(String bank, int checksPerSecond) {
        return new GatewaySettings(
                BANK.url(),
                PAYMENT_KEY,
                Duration.ofSeconds(1),
                Duration.ofMinutes(5),
                CALLS_PER_BANK,
                List.of(Duration.ofMillis(300), Duration.ofSeconds(3), Duration.ofSeconds(6)),
                checksPerSecond,
                5,
                Duration.ofSeconds(30),
                Duration.ofMinutes(10),
                Map.of(bank, SECRET));
    }
}

package io.github.airajena.nirnay.sim;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.sim.Outage.Outcome;
import io.github.airajena.nirnay.sim.Outage.Plan;
import io.github.airajena.nirnay.sim.Outage.Setup;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What docs/09 claims about an outage, for more than the one seed in the table. */
class OutageTest {

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3})
    void theSharedLimitProtectsNewPayoutsAndChecks(long seed) {
        Outcome outcome = Outage.run(Plan.NIRNAY, Setup.DEFAULT, seed);

        assertThat(outcome.newPayoutsFailed()).isZero();
        assertThat(outcome.neverAnswered()).isZero();
        assertThat(outcome.mostChecksOfOnePayment()).isLessThanOrEqualTo(3);
        assertThat(outcome.mostChecksInOneSecond()).isLessThanOrEqualTo(Setup.DEFAULT.checksPerSecond());
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3})
    void aCircuitBreakerAloneLetsEverybodyBackInAtOnce(long seed) {
        Outcome outcome = Outage.run(Plan.CIRCUIT_BREAKER, Setup.DEFAULT, seed);

        assertThat(outcome.mostChecksInOneSecond()).isGreaterThan(Setup.DEFAULT.bankPerSecond());
        assertThat(outcome.newPayoutsFailed()).isPositive();
    }
}

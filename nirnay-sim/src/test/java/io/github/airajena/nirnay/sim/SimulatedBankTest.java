package io.github.airajena.nirnay.sim;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Dice;
import io.github.airajena.nirnay.sim.bank.Faults;
import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The banks have to misbehave exactly as docs/09 §3 says. */
class SimulatedBankTest {

    private static final Instant START = Instant.parse("2027-01-10T06:00:00Z");
    private static final Money AMOUNT = Money.ofPaise(400_000);
    private static final String REFERENCE = "r-1";

    @Test
    void bankARecognisesAReferenceForEver() {
        assertThat(paymentsAfterRepeating(BankType.A, Duration.ofDays(3))).isEqualTo(1);
    }

    @Test
    void bankBForgetsAReferenceAfterFiveMinutes() {
        assertThat(paymentsAfterRepeating(BankType.B, Duration.ofMinutes(4))).isEqualTo(1);
        assertThat(paymentsAfterRepeating(BankType.B, Duration.ofMinutes(5))).isEqualTo(2);
    }

    @Test
    void bankCRejectsExpiredRequestsButPaysRepeatedOnes() {
        assertThat(paymentsAfterRepeating(BankType.C, Duration.ofSeconds(10))).isEqualTo(2);
        assertThat(paymentsAfterRepeating(BankType.C, Duration.ofMinutes(2))).isEqualTo(1);
    }

    @Test
    void bankDPaysEverything() {
        assertThat(paymentsAfterRepeating(BankType.D, Duration.ofHours(5))).isEqualTo(2);
    }

    @Test
    void aReturnIsInTheFileOfTheNextDay() {
        Faults alwaysReturns = new Faults(0, 0, 0, 0, 1, 0, 1, 1, 0, 0, 0, 0, 0, 0);
        Scheduler scheduler = new Scheduler(START);
        SimulatedBank<String> bank = new SimulatedBank<>(BankType.D, alwaysReturns, scheduler, (_, _) -> {});
        var today = START.atZone(SimulatedBank.ZONE).toLocalDate();

        bank.receive(request(), Dice.of(1, "test"));

        assertThat(bank.rowsOf(today))
                .containsExactly(new SimulatedBank.Row<>(1, REFERENCE, true, AMOUNT, today.atTime(11, 30)));
        assertThat(bank.rowsOf(today.plusDays(1)))
                .containsExactly(new SimulatedBank.Row<>(
                        1, REFERENCE, false, AMOUNT, today.plusDays(1).atTime(11, 30)));
        assertThat(bank.movements())
                .extracting(SimulatedBank.Movement::amount)
                .containsExactly(AMOUNT, AMOUNT.negated());
    }

    private static long paymentsAfterRepeating(BankType type, Duration pause) {
        Scheduler scheduler = new Scheduler(START);
        SimulatedBank<String> bank = new SimulatedBank<>(type, Faults.NONE, scheduler, (_, _) -> {});
        scheduler.after(Duration.ZERO, () -> bank.receive(request(), Dice.of(1, "test")));
        scheduler.after(pause, () -> bank.receive(request(), Dice.of(2, "test")));
        scheduler.runUntilNothingIsLeft();
        return bank.movements().size();
    }

    private static SimulatedBank.Request<String> request() {
        return new SimulatedBank.Request<>(REFERENCE, AMOUNT, START.plusSeconds(60));
    }
}

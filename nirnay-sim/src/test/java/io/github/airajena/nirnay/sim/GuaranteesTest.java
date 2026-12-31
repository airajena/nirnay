package io.github.airajena.nirnay.sim;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Faults;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** G1 to G7 hold in long, strange histories (NFR-2). */
class GuaranteesTest {

    private static final int SEEDS = Integer.getInteger("nirnay.seeds", 10_000);

    @Test
    void holdForEverySeed() {
        List<String> failures = LongStream.range(0, SEEDS)
                .parallel()
                .boxed()
                .flatMap(Simulate::trialsOf)
                .map(trial -> new Failure(trial, trial.run()))
                .filter(failure -> !failure.violations().isEmpty())
                .limit(5)
                .map(failure -> failure.trial().command() + "\n  " + failure.violations())
                .toList();

        assertThat(failures).isEmpty();
    }

    private record Failure(Trial trial, List<Checker.Violation> violations) {}

    /** Otherwise a seed would be worthless for finding a mistake again. */
    @Test
    void theSameSeedGivesTheSameHistory() {
        for (long seed = 0; seed < 100; seed++) {
            Trial trial = new Trial(seed, BankType.D, true);
            List<String> first = new ArrayList<>();
            List<String> second = new ArrayList<>();

            trial.run(Judgement.SOUND, first::add);
            trial.run(Judgement.SOUND, second::add);

            assertThat(first).isNotEmpty().isEqualTo(second);
        }
    }

    /** G4: a message that comes twice must not move a single paisa. */
    @Test
    void deliveringEverythingTwiceChangesNothing() {
        for (long seed = 0; seed < 1_000; seed++) {
            for (BankType bank : BankType.values()) {
                assertThat(postings(seed, bank, 1)).isEqualTo(postings(seed, bank, 0));
            }
        }
    }

    private static List<Ledger.Posting> postings(long seed, BankType bank, double deliveredTwice) {
        Ledger ledger = new Ledger();
        var shared = new Nirnay.Bank(bank.profile(), RiskLimit.unlimited(), ledger, Judgement.SOUND);
        SimulatedWorld.run(
                seed,
                bank,
                Faults.LYING.withDeliveredTwice(deliveredTwice),
                2,
                (payout, world) -> new Nirnay(payout, SimulatedWorld.AMOUNT, shared, world));
        return ledger.postings();
    }
}

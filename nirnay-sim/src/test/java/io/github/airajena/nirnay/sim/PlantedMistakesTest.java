package io.github.airajena.nirnay.sim;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.BankProfile;
import io.github.airajena.nirnay.core.Books;
import io.github.airajena.nirnay.core.Decisions;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Payout;
import io.github.airajena.nirnay.core.ReviewReason;
import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** A test suite that never fails proves nothing. Each known mistake has to be noticed (docs/08 §5). */
class PlantedMistakesTest {

    private static final int SEEDS = 1_000;

    static Stream<Arguments> mistakes() {
        return Stream.of(
                mistake("trusts an early 'not found'", "G1", new Judgement() {
                    @Override
                    boolean provesNotFound(BankProfile profile, Instant sendBefore, Instant askedAt) {
                        return true;
                    }
                }),
                mistake("treats a cut-off file as complete", "G1", new Judgement() {
                    @Override
                    boolean canBeLoaded(BankFile file) {
                        return true;
                    }
                }),
                mistake("resends after a crash between claim and call", "G1", new Judgement() {
                    @Override
                    void send(Design.World world, SimulatedBank.Request<Reference> request) {
                        world.send(request);
                        boolean crashed = world.dice(
                                        "restart", request.reference().attempt())
                                .chance(0.1);
                        if (crashed) {
                            world.after(Duration.ofMinutes(1), () -> world.send(request));
                        }
                    }
                }),
                mistake("books the requested amount instead of the one in the file", "G2", new Judgement() {
                    @Override
                    Money amountToBook(SimulatedBank.Row<Reference> row, Money requested) {
                        return requested;
                    }
                }),
                mistake("keeps recoveries outside the formula", "G3", new Judgement() {
                    @Override
                    Books booksOf(Payout payout) {
                        Decisions withoutPeople =
                                new Decisions(payout.decisions().givenBack(), Money.ZERO, Money.ZERO);
                        return Books.target(new Payout(payout.amount(), payout.attempts(), withoutPeople));
                    }
                }),
                mistake("asks until there is an answer", "G5", new Judgement() {
                    @Override
                    List<Duration> checkTimes() {
                        return LongStream.rangeClosed(1, 10)
                                .mapToObj(i -> Duration.ofMinutes(10 * i))
                                .toList();
                    }
                }),
                mistake("asks too early", "G5", new Judgement() {
                    @Override
                    List<Duration> checkTimes() {
                        return List.of(Duration.ofSeconds(30));
                    }
                }),
                mistake("reads the risk limit first, then adds to it", "G6", new Judgement() {
                    @Override
                    boolean hasRoom(RiskLimit limit, Money amount) {
                        // What every refund sees that read the limit before the others were booked.
                        return amount.compareTo(limit.limit()) <= 0;
                    }
                }),
                mistake("opens no case for a conflict without a file", "G7", new Judgement() {
                    @Override
                    boolean opensCase(ReviewReason reason) {
                        return reason != ReviewReason.NO_FILE_WILL_SETTLE_IT;
                    }
                }));
    }

    @ParameterizedTest(name = "{0} breaks {1}")
    @MethodSource("mistakes")
    void areNoticed(Judgement mistake, String guarantee) {
        var broken = LongStream.range(0, SEEDS)
                .parallel()
                .boxed()
                .flatMap(Simulate::trialsOf)
                .flatMap(trial -> trial.run(mistake, _ -> {}).stream())
                .map(Checker.Violation::guarantee)
                .collect(Collectors.toSet());

        assertThat(broken).contains(guarantee);
    }

    private static Arguments mistake(String name, String breaks, Judgement judgement) {
        return Arguments.of(Named.of(name, judgement), breaks);
    }
}

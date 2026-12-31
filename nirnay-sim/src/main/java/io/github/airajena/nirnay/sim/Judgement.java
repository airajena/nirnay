package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.BankProfile;
import io.github.airajena.nirnay.core.Books;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Payout;
import io.github.airajena.nirnay.core.ReviewReason;
import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The places where a mistake would do the most harm, done right.
 *
 * <p>Tests replace them one at a time, to prove that the checker notices (docs/08 §5).
 */
class Judgement {

    static final Judgement SOUND = new Judgement();

    boolean provesNotFound(BankProfile profile, Instant sendBefore, Instant askedAt) {
        return profile.provesNotFound(sendBefore, askedAt);
    }

    boolean canBeLoaded(BankFile file) {
        return file.isComplete();
    }

    /** The bank's amount wins over ours (FR-12). */
    Money amountToBook(SimulatedBank.Row<Reference> row, Money requested) {
        return row.amount();
    }

    Books booksOf(Payout payout) {
        return Books.target(payout);
    }

    boolean opensCase(ReviewReason reason) {
        return true;
    }

    /** Once, whatever happens (FR-20). */
    void send(Design.World world, SimulatedBank.Request<Reference> request) {
        world.send(request);
    }

    boolean hasRoom(RiskLimit limit, Money amount) {
        return limit.hasRoomFor(amount);
    }

    /** When to ask, counted from the creation of the attempt (G5). */
    List<Duration> checkTimes() {
        return List.of(Duration.ofSeconds(90), Duration.ofMinutes(10), Duration.ofMinutes(110));
    }
}

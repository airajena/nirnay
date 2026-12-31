package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.bank.Answer;
import io.github.airajena.nirnay.sim.bank.Dice;
import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** One way to bring a payout to an end, for one payout. */
interface Design {

    void start();

    /** The bank answered, called back, or the gateway proved that nothing was sent. */
    void onMessage(Reference reference, Message message);

    /** A daily file arrived. It may be incomplete. */
    void onFile(BankFile file);

    Report report();

    /** What reaches us about one attempt outside of files and status checks. */
    sealed interface Message {
        record FromBank(Answer answer) implements Message {}

        record NotSent() implements Message {}
    }

    /** What a design can do. */
    interface World {
        Instant now();

        void after(Duration delay, Runnable action);

        /** Sends a request at most once. It may arrive late or never. */
        void send(SimulatedBank.Request<Reference> request);

        /** Asks the bank. The answer is empty for "not found". If the check fails, there is no answer at all. */
        void ask(Reference reference, Consumer<Optional<Answer>> onAnswer);

        /** Chance for the decisions of people. */
        Dice dice(String question, long... details);

        void log(String event);
    }

    /**
     * What a design believes at the end.
     *
     * @param moved the money that left the bank, according to our books
     * @param completed whether the payout was made, and the customer paid for it
     * @param customerServedAt when the money was first either paid or given back
     * @param outcomeKnownAt when nothing was in doubt any more
     * @param refundedInDoubt whether the money was given back without knowing the outcome
     */
    record Report(
            Money moved,
            boolean completed,
            @Nullable Instant customerServedAt,
            @Nullable Instant outcomeKnownAt,
            boolean refundedInDoubt) {}
}

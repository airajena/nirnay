package io.github.airajena.nirnay.core;

import static io.github.airajena.nirnay.core.Examples.AMOUNT;
import static io.github.airajena.nirnay.core.Examples.returned;
import static io.github.airajena.nirnay.core.Examples.settled;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Fact.Returned;
import io.github.airajena.nirnay.core.Fact.Settled;
import io.github.airajena.nirnay.core.Fact.Signal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Plays every sequence of up to five different events against one attempt, posting after each event as the service will
 * do (NFR-1). Whatever the order, the same events must lead to the same books and the same use of the risk limit (G4).
 */
class EveryOrderTest {

    private static final int LONGEST_SEQUENCE = 5;
    private static final Money ONE_RUPEE_MORE = Money.ofPaise(400_100);

    private sealed interface Event {
        record Arrived(Fact fact) implements Event {}

        enum Decided implements Event {
            GIVEN_BACK,
            RECOVERED,
            WRITTEN_OFF
        }
    }

    private static final List<Event> EVENTS = events();

    /** What the ledger says after a sequence of postings. */
    private record Ledger(Books books, Money riskUsed) {}

    private final Map<Set<Event>, Ledger> firstResult = new HashMap<>();
    private final Deque<Event> sequence = new ArrayDeque<>();
    private int sequences;

    @Test
    void sameEventsInAnyOrderGiveTheSameBooks() {
        play(new Ledger(Books.target(evaluate()), Money.ZERO));

        assertThat(EVENTS).hasSize(13);
        assertThat(sequences).isEqualTo(1 + 13 + 13 * 12 + 13 * 12 * 11 + 13 * 12 * 11 * 10 + 13 * 12 * 11 * 10 * 9);
    }

    private void play(Ledger ledger) {
        sequences++;
        Ledger first = firstResult.putIfAbsent(Set.copyOf(sequence), ledger);
        if (first == null) {
            checkAgainstFile(ledger.books());
            checkNothingIsForgotten();
        } else if (!first.equals(ledger)) {
            assertThat(ledger).as("after %s", sequence).isEqualTo(first);
        }
        if (sequence.size() == LONGEST_SEQUENCE) {
            return;
        }
        for (Event event : EVENTS) {
            if (!sequence.contains(event)) {
                sequence.addLast(event);
                play(post(ledger, Books.target(evaluate())));
                sequence.removeLast();
            }
        }
    }

    /** Adds the difference entry by entry, and moves the used risk by the same difference. */
    private static Ledger post(Ledger ledger, Books target) {
        Books books = ledger.books();
        for (var change : target.changesFrom(books).entrySet()) {
            books = books.with(change.getKey(), books.balance(change.getKey()).plus(change.getValue()));
        }
        Money used =
                ledger.riskUsed().plus(books.moneyAtRisk()).minus(ledger.books().moneyAtRisk());
        return new Ledger(books, used);
    }

    private Payout evaluate() {
        List<Fact> facts = new ArrayList<>();
        Decisions decisions = Decisions.NONE;
        for (Event event : sequence) {
            switch (event) {
                case Event.Arrived(var fact) -> facts.add(fact);
                case Event.Decided.GIVEN_BACK -> decisions = decisions.giveBack();
                case Event.Decided.RECOVERED -> decisions = decisions.recover(AMOUNT);
                case Event.Decided.WRITTEN_OFF -> decisions = decisions.writeOff(AMOUNT);
            }
        }
        return new Payout(AMOUNT, List.of(Attempt.of(facts)), decisions);
    }

    /** G2: once a file lists the attempt, our bank account shows exactly what the file shows. */
    private void checkAgainstFile(Books books) {
        long fileTotal = 0;
        boolean listed = false;
        for (Event event : sequence) {
            if (event instanceof Event.Arrived(Settled(var _, var amount))) {
                fileTotal -= amount.paise();
                listed = true;
            } else if (event instanceof Event.Arrived(Returned(var _, var amount))) {
                fileTotal += amount.paise();
                listed = true;
            }
        }
        if (listed) {
            assertThat(books.balance(Account.BANK).paise())
                    .as("after %s", sequence)
                    .isEqualTo(fileTotal);
        }
    }

    /** G7: once all files are in, the payout is finished, or something will be done, or a person is asked. */
    private void checkNothingIsForgotten() {
        boolean allFilesAreIn = sequence.stream()
                .anyMatch(event -> event instanceof Event.Arrived(var fact)
                        && (fact == Signal.ABSENT || !(fact instanceof Signal)));
        if (!allFilesAreIn) {
            return;
        }
        Payout payout = evaluate();
        Resolution resolution = new Resolver(3).resolve(payout, Moment.LATE);
        boolean finished =
                !payout.isInDoubt() && resolution.books().balance(Account.RISK).isZero();
        assertThat(finished
                        || resolution.nextAction() != NextAction.WAIT
                        || !resolution.reviewReasons().isEmpty())
                .as("after %s: %s", sequence, resolution)
                .isTrue();
    }

    private static List<Event> events() {
        List<Event> events = new ArrayList<>();
        for (Signal signal : Signal.values()) {
            events.add(new Event.Arrived(signal));
        }
        events.add(new Event.Arrived(settled(1, AMOUNT)));
        events.add(new Event.Arrived(settled(2, ONE_RUPEE_MORE)));
        events.add(new Event.Arrived(returned(3, AMOUNT)));
        events.addAll(List.of(Event.Decided.values()));
        return List.copyOf(events);
    }
}

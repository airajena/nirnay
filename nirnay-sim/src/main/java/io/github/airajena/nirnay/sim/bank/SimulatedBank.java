package io.github.airajena.nirnay.sim.bank;

import io.github.airajena.nirnay.core.Money;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * A bank with its own books. What it does and what it says are two different things (docs/10).
 *
 * <p>Not safe for several threads.
 *
 * @param <R> how the caller names one request
 */
public final class SimulatedBank<R> {

    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private static final Money ONE_RUPEE = Money.ofPaise(100);
    private static final Duration CLOCK_ERROR = Duration.ofSeconds(30);
    private static final List<Duration> CALLBACK_DELAYS =
            List.of(Duration.ofSeconds(1), Duration.ofMinutes(1), Duration.ofMinutes(67), Duration.ofHours(25));

    public record Request<R>(R reference, Money amount, Instant validUntil) {}

    /** Money that really moved. Negative if it came back. This list is the answer key of all checks. */
    public record Movement<R>(R reference, Money amount) {}

    /**
     * One line of a daily file.
     *
     * @param debit whether it is a payment. Otherwise money came back
     * @param bookedAt in the time zone of the bank
     */
    public record Row<R>(int number, R reference, boolean debit, Money amount, LocalDateTime bookedAt) {}

    /** The direct answer to a request, and how long it takes to reach us. */
    public record Reply(Answer answer, Duration after) {}

    private record Handled(Instant at, Answer said) {}

    private final BankType type;
    private final Timeline timeline;
    private final BiConsumer<R, Answer> callback;

    private final Map<R, Handled> handled = new HashMap<>();
    private final Map<LocalDate, List<Row<R>>> rowsByDay = new HashMap<>();
    private final List<Movement<R>> movements = new ArrayList<>();
    private Faults faults;

    /** @param callback receives what the bank reports later and on its own */
    public SimulatedBank(BankType type, Faults faults, Timeline timeline, BiConsumer<R, Answer> callback) {
        this.type = type;
        this.faults = faults;
        this.timeline = timeline;
        this.callback = callback;
    }

    public void changeFaults(Faults faults) {
        this.faults = faults;
    }

    /**
     * A request arrives. The dice decide everything about it, so equal dice mean an equal fate.
     *
     * @return empty if the bank rejects the request without a word, or if its answer gets lost
     */
    public Optional<Reply> receive(Request<R> request, Dice dice) {
        Instant now = timeline.now();
        Duration clockError = dice.upTo(CLOCK_ERROR);
        if (type.honoursExpiry() && now.isAfter(request.validUntil().plus(clockError))) {
            return Optional.empty();
        }
        Handled earlier = handled.get(request.reference());
        if (earlier != null && now.isBefore(earlier.at().plus(type.remembersReferencesFor()))) {
            return reply(earlier.said(), dice);
        }
        Answer truth = decide(dice);
        Answer said = wordsFor(truth, dice);
        handled.put(request.reference(), new Handled(now, said));
        if (truth == Answer.PAID) {
            pay(request, dice);
        }
        Optional<Reply> reply = reply(said, dice);
        callBack(request.reference(), said, dice);
        return reply;
    }

    /** How long after midnight the file of the past day is ready. */
    public static Duration fileDelay(Dice dice) {
        return dice.between(Duration.ofHours(1), Duration.ofMinutes(330));
    }

    /** Answers a status check. Empty means "not found". */
    public Optional<Answer> find(R reference) {
        return Optional.ofNullable(handled.get(reference)).map(Handled::said);
    }

    /** Writes something into a daily file that no request asked for, such as a fee. It really moves money. */
    public void book(R reference, Money amount, LocalDate day) {
        movements.add(new Movement<>(reference, amount));
        List<Row<R>> rows = rowsByDay.computeIfAbsent(day, _ -> new ArrayList<>());
        boolean debit = amount.isPositive();
        rows.add(new Row<>(
                rows.size() + 1,
                reference,
                debit,
                debit ? amount : amount.negated(),
                day.atTime(LocalTime.ofInstant(timeline.now(), ZONE))));
    }

    public List<Row<R>> rowsOf(LocalDate day) {
        return List.copyOf(rowsByDay.getOrDefault(day, List.of()));
    }

    public List<Movement<R>> movements() {
        return List.copyOf(movements);
    }

    private Answer decide(Dice dice) {
        double roll = dice.roll();
        if (roll < faults.paid()) {
            return Answer.PAID;
        }
        return roll < faults.paid() + faults.refused() ? Answer.REFUSED : Answer.DECLINED;
    }

    private Answer wordsFor(Answer truth, Dice dice) {
        double roll = dice.roll();
        if (truth == Answer.PAID) {
            return roll < faults.saysNoButPaid() ? Answer.DECLINED : Answer.PAID;
        }
        return roll < faults.saysYesButDidNot() ? Answer.PAID : truth;
    }

    private void pay(Request<R> request, Dice dice) {
        Money amount = request.amount();
        if (dice.chance(faults.wrongAmount())) {
            amount = dice.chance(0.5) ? amount.plus(ONE_RUPEE) : amount.minus(ONE_RUPEE);
        }
        LocalDate today = timeline.businessDate();
        book(request.reference(), amount, today);
        if (dice.chance(faults.returned())) {
            book(request.reference(), amount.negated(), today.plusDays(1));
        }
    }

    private Optional<Reply> reply(Answer said, Dice dice) {
        return dice.chance(faults.answered())
                ? Optional.of(new Reply(said, dice.between(Duration.ofMillis(50), Duration.ofSeconds(8))))
                : Optional.empty();
    }

    /** Sends none, one or two messages, some of them a day late. */
    private void callBack(R reference, Answer said, Dice dice) {
        int callbacks = List.of(0, 1, 1, 2).get(dice.below(4));
        for (int i = 0; i < callbacks; i++) {
            Duration longest = CALLBACK_DELAYS.get(dice.below(CALLBACK_DELAYS.size()));
            timeline.after(dice.upTo(longest), () -> callback.accept(reference, said));
        }
    }
}

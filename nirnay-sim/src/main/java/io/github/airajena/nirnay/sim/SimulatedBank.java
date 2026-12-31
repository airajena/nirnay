package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;

/** A bank with its own books. What it does and what it says are two different things (docs/10). */
final class SimulatedBank {

    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private static final Money ONE_RUPEE = Money.ofPaise(100);
    private static final Duration CLOCK_ERROR = Duration.ofSeconds(30);
    private static final List<Duration> CALLBACK_DELAYS =
            List.of(Duration.ofSeconds(1), Duration.ofMinutes(1), Duration.ofMinutes(67), Duration.ofHours(25));

    record Request(Reference reference, Money amount, Instant validUntil) {}

    /** Money that really moved. Negative if it came back. This list is the answer key of all checks. */
    record Movement(Reference reference, Money amount) {}

    private record Handled(Instant at, Answer said) {}

    private final BankType type;
    private final Faults faults;
    private final Scheduler scheduler;
    private final BiConsumer<Reference, Answer> toClient;

    private final Map<Reference, Handled> handled = new HashMap<>();
    private final Map<LocalDate, List<BankFile.Row>> rowsByDay = new HashMap<>();
    private final List<Movement> movements = new ArrayList<>();

    SimulatedBank(BankType type, Faults faults, Scheduler scheduler, BiConsumer<Reference, Answer> toClient) {
        this.type = type;
        this.faults = faults;
        this.scheduler = scheduler;
        this.toClient = toClient;
    }

    /** A request arrives. The dice decide everything about it, so equal dice mean an equal fate. */
    void receive(Request request, Dice dice) {
        Instant now = scheduler.now();
        Duration clockError = dice.upTo(CLOCK_ERROR);
        if (type.honoursExpiry() && now.isAfter(request.validUntil().plus(clockError))) {
            return;
        }
        Handled earlier = handled.get(request.reference());
        if (earlier != null && now.isBefore(earlier.at().plus(type.remembersReferencesFor()))) {
            answer(request.reference(), earlier.said(), dice);
            return;
        }
        Answer truth = decide(dice);
        Answer said = wordsFor(truth, dice);
        handled.put(request.reference(), new Handled(now, said));
        if (truth == Answer.PAID) {
            pay(request, dice);
        }
        answer(request.reference(), said, dice);
        callBack(request.reference(), said, dice);
    }

    /** Answers a status check. Empty means "not found". */
    Optional<Answer> find(Reference reference) {
        return Optional.ofNullable(handled.get(reference)).map(Handled::said);
    }

    List<BankFile.Row> rowsOf(LocalDate day) {
        return List.copyOf(rowsByDay.getOrDefault(day, List.of()));
    }

    List<Movement> movements() {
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

    private void pay(Request request, Dice dice) {
        Money amount = request.amount();
        if (dice.chance(faults.wrongAmount())) {
            amount = dice.chance(0.5) ? amount.plus(ONE_RUPEE) : amount.minus(ONE_RUPEE);
        }
        LocalDate today = LocalDate.ofInstant(scheduler.now(), ZONE);
        record(request.reference(), amount, today);
        if (dice.chance(faults.returned())) {
            record(request.reference(), amount.negated(), today.plusDays(1));
        }
    }

    private void record(Reference reference, Money amount, LocalDate day) {
        movements.add(new Movement(reference, amount));
        List<BankFile.Row> rows = rowsByDay.computeIfAbsent(day, _ -> new ArrayList<>());
        boolean debit = amount.isPositive();
        rows.add(new BankFile.Row(rows.size() + 1, reference, debit, debit ? amount : amount.negated()));
    }

    private void answer(Reference reference, Answer said, Dice dice) {
        if (dice.chance(faults.answered())) {
            scheduler.after(
                    dice.between(Duration.ofMillis(50), Duration.ofSeconds(8)), () -> toClient.accept(reference, said));
        }
    }

    /** Sends none, one or two messages, some of them a day late. */
    private void callBack(Reference reference, Answer said, Dice dice) {
        int callbacks = List.of(0, 1, 1, 2).get(dice.below(4));
        for (int i = 0; i < callbacks; i++) {
            Duration longest = CALLBACK_DELAYS.get(dice.below(CALLBACK_DELAYS.size()));
            scheduler.after(dice.upTo(longest), () -> toClient.accept(reference, said));
        }
    }
}

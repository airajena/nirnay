package io.github.airajena.nirnay.bank;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.bank.Answer;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Dice;
import io.github.airajena.nirnay.sim.bank.Faults;
import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

/** One simulated bank, safe for many threads. */
final class Bank {

    /** How often we were called about one reference. Repeats show up here even if the bank ignored them. */
    record Calls(String reference, int payments, int checks) {}

    /** Whether the bank can be reached at all. */
    enum Mode {
        NORMAL,
        /** Answers every call with an error, and does nothing. */
        DOWN,
        /** Accepts every call, does nothing and stays silent. */
        HANGING
    }

    /** A request that travels longer than this gets no direct answer. Callers have given up by then. */
    private static final Duration LONGEST_DIRECT_TRAVEL = Duration.ofSeconds(3);

    static final int UNLIMITED = Integer.MAX_VALUE;

    private static final Duration CUT_OFF_FOR = Duration.ofHours(2);

    private final String code;
    private final BankType type;
    private final long seed;
    private final BankClock clock;
    private final SimulatedBank<String> rules;
    private final Map<String, Integer> requests = new HashMap<>();
    private final Map<String, Integer> checks = new HashMap<>();
    private Faults faults = Faults.UNRELIABLE;
    private volatile Mode mode = Mode.NORMAL;
    private int callsPerSecond = UNLIMITED;
    private long currentSecond;
    private int callsInCurrentSecond;

    Bank(String code, BankType type, long seed, BankClock clock, BiConsumer<String, Answer> callback) {
        this.code = code;
        this.type = type;
        this.seed = seed;
        this.clock = clock;
        this.rules = new SimulatedBank<>(type, faults, clock, callback);
    }

    /**
     * Takes a request. What happens to it and what the caller hears are two different things.
     *
     * @return empty if the caller gets no usable answer. The request may still arrive, even hours later
     */
    synchronized CompletableFuture<Optional<Answer>> pay(String reference, Money amount, Instant validUntil) {
        Dice dice = dice("pay", reference, requests.merge(reference, 1, Integer::sum));
        Duration travel = faults.travelTime(dice.roll(), dice).orElse(null);
        if (travel == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        var request = new SimulatedBank.Request<>(reference, amount, clock.atBank(validUntil));
        CompletableFuture<Optional<Answer>> answer = new CompletableFuture<>();
        clock.after(
                travel,
                () -> receive(request, dice)
                        .ifPresentOrElse(
                                reply -> clock.after(reply.after(), () -> answer.complete(Optional.of(reply.answer()))),
                                () -> answer.complete(Optional.empty())));
        return travel.compareTo(LONGEST_DIRECT_TRAVEL) > 0
                ? CompletableFuture.completedFuture(Optional.empty())
                : answer;
    }

    private synchronized Optional<SimulatedBank.Reply> receive(SimulatedBank.Request<String> request, Dice dice) {
        return rules.receive(request, dice);
    }

    /** What the bank says about a reference. Empty for "not found". */
    synchronized Optional<Answer> find(String reference) {
        return rules.find(reference);
    }

    /** Whether the next status check for this reference gets no usable answer. */
    synchronized boolean nextCheckFails(String reference) {
        return dice("check", reference, checks.merge(reference, 1, Integer::sum))
                .chance(faults.checkFails());
    }

    /** Chooses how a missing answer looks like. */
    synchronized Trouble troubleFor(String reference) {
        int number = requests.getOrDefault(reference, 0) + checks.getOrDefault(reference, 0);
        Trouble[] all = Trouble.values();
        return all[dice("trouble", reference, number).below(all.length)];
    }

    /** The text of a daily file. Empty while it is not ready. */
    synchronized Optional<String> file(LocalDate day) {
        if (!day.isBefore(clock.businessDate())) {
            return Optional.empty();
        }
        Dice dice = dice("file", day.toString(), 0);
        Instant ready = clock.endOf(day).plus(SimulatedBank.fileDelay(dice));
        if (clock.now().isBefore(ready)) {
            return Optional.empty();
        }
        List<SimulatedBank.Row<String>> rows = rules.rowsOf(day);
        boolean cutOff = dice.chance(faults.cutOffFile()) && clock.now().isBefore(ready.plus(CUT_OFF_FOR));
        return Optional.of(
                cutOff
                        ? FileText.cutOff(code, day, rows, rows.isEmpty() ? 0 : dice.below(rows.size()))
                        : FileText.complete(code, day, rows));
    }

    /** Books something that no request asked for. */
    synchronized void book(String reference, Money amount, LocalDate day) {
        rules.book(reference, amount, day);
    }

    /** The answer key: the money that really moved. */
    synchronized List<SimulatedBank.Movement<String>> movements() {
        return rules.movements();
    }

    synchronized List<Calls> calls() {
        return Stream.concat(requests.keySet().stream(), checks.keySet().stream())
                .distinct()
                .sorted()
                .map(reference ->
                        new Calls(reference, requests.getOrDefault(reference, 0), checks.getOrDefault(reference, 0)))
                .toList();
    }

    BankType type() {
        return type;
    }

    synchronized Faults faults() {
        return faults;
    }

    synchronized void changeFaults(Faults faults) {
        this.faults = faults;
        rules.changeFaults(faults);
    }

    /** Whether a call that arrives now can be handled. A bank that is back after an outage is often still weak. */
    synchronized boolean hasRoom() {
        long second = System.nanoTime() / 1_000_000_000;
        if (second != currentSecond) {
            currentSecond = second;
            callsInCurrentSecond = 0;
        }
        return ++callsInCurrentSecond <= callsPerSecond;
    }

    /** Payments and status checks together, in real time and not in the time of the bank. */
    synchronized void changeCapacity(int callsPerSecond) {
        this.callsPerSecond = callsPerSecond;
    }

    Mode mode() {
        return mode;
    }

    void changeMode(Mode mode) {
        this.mode = mode;
    }

    private Dice dice(String question, String about, int number) {
        return Dice.of(seed, code + " " + question + " " + about, number);
    }
}

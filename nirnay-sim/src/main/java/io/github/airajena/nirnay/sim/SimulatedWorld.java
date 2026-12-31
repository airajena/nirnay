package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.Design.Message;
import io.github.airajena.nirnay.sim.bank.Answer;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Dice;
import io.github.airajena.nirnay.sim.bank.Faults;
import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/** One bank, some payouts, and everything between them. */
final class SimulatedWorld {

    static final Money AMOUNT = Money.ofPaise(400_000);

    private static final LocalDate FIRST_DAY = LocalDate.of(2027, 1, 10);
    /** Enough for a payout of the first day, its last attempt on the second, and a return on the fourth. */
    private static final int DAYS = 6;

    /** Creates the design for one payout. */
    interface Maker<D extends Design> {
        D make(int payout, Design.World world);
    }

    /** A request or a question that left us. */
    record Contact(Reference reference, Instant at) {}

    /**
     * What happened to one payout.
     *
     * @param movements the money that the bank really moved. Negative if it came back
     * @param sent every request, also those that got lost
     * @param asked every status check, also those without an answer
     */
    record Result<D extends Design>(
            D design, Instant requestedAt, List<Money> movements, List<Contact> sent, List<Contact> asked) {

        Money reallyMoved() {
            return movements.stream().reduce(Money.ZERO, Money::plus);
        }

        long payments() {
            return movements.stream().filter(Money::isPositive).count();
        }
    }

    private final long seed;
    private final Faults faults;
    private final Consumer<String> log;
    private final Scheduler scheduler;
    private final SimulatedBank<Reference> bank;
    private final List<Design> designs = new ArrayList<>();
    private final List<Contact> sent = new ArrayList<>();
    private final List<Contact> asked = new ArrayList<>();
    private final Map<Reference, Integer> timesSent = new HashMap<>();
    private final Map<Reference, Integer> timesAsked = new HashMap<>();
    private long deliveries;

    private SimulatedWorld(long seed, BankType type, Faults faults, Consumer<String> log) {
        this.seed = seed;
        this.faults = faults;
        this.log = log;
        this.scheduler =
                new Scheduler(FIRST_DAY.atStartOfDay(SimulatedBank.ZONE).toInstant());
        this.bank = new SimulatedBank<>(
                type, faults, scheduler, (reference, answer) -> deliver(reference, new Message.FromBank(answer)));
    }

    static <D extends Design> List<Result<D>> run(
            long seed, BankType type, Faults faults, int payouts, Maker<D> maker) {
        return run(seed, type, faults, payouts, maker, _ -> {});
    }

    static <D extends Design> List<Result<D>> run(
            long seed, BankType type, Faults faults, int payouts, Maker<D> maker, Consumer<String> log) {
        SimulatedWorld world = new SimulatedWorld(seed, type, faults, log);
        List<D> designs = new ArrayList<>();
        List<Instant> requestedAt = new ArrayList<>();
        for (int payout = 0; payout < payouts; payout++) {
            D design = maker.make(payout, world.new View(payout));
            designs.add(design);
            world.designs.add(design);
            Instant start =
                    world.scheduler.now().plus(world.dice("start", payout).upTo(Duration.ofHours(21)));
            requestedAt.add(start);
            world.scheduler.at(start, design::start);
        }
        world.planFiles();
        world.scheduler.runUntilNothingIsLeft();

        List<Result<D>> results = new ArrayList<>();
        for (int payout = 0; payout < payouts; payout++) {
            results.add(world.resultOf(payout, designs.get(payout), requestedAt.get(payout)));
        }
        return results;
    }

    private <D extends Design> Result<D> resultOf(int payout, D design, Instant requestedAt) {
        List<Money> movements = bank.movements().stream()
                .filter(movement -> movement.reference().payout() == payout)
                .map(SimulatedBank.Movement::amount)
                .toList();
        return new Result<>(design, requestedAt, movements, contactsOf(payout, sent), contactsOf(payout, asked));
    }

    private static List<Contact> contactsOf(int payout, List<Contact> all) {
        return all.stream()
                .filter(contact -> contact.reference().payout() == payout)
                .toList();
    }

    private Dice dice(String question, long... details) {
        return Dice.of(seed, question, details);
    }

    private void planFiles() {
        for (int i = 0; i < DAYS; i++) {
            LocalDate day = FIRST_DAY.plusDays(i);
            Dice dice = dice("file", i);
            Instant ready =
                    day.plusDays(1).atStartOfDay(SimulatedBank.ZONE).toInstant().plus(SimulatedBank.fileDelay(dice));
            if (dice.chance(faults.cutOffFile())) {
                scheduler.at(ready, () -> publish(day, true, dice));
                ready = ready.plus(Duration.ofHours(2));
            }
            scheduler.at(ready, () -> publish(day, false, dice));
        }
    }

    private void publish(LocalDate day, boolean cutOff, Dice dice) {
        List<SimulatedBank.Row<Reference>> rows = bank.rowsOf(day);
        // Without rows nothing can be cut off. The last line is missing then, which is the same to the reader.
        List<SimulatedBank.Row<Reference>> visible =
                cutOff && !rows.isEmpty() ? rows.subList(0, dice.below(rows.size())) : rows;
        BankFile file = new BankFile(day, visible, cutOff && rows.isEmpty() ? 1 : rows.size());
        onceOrTwice(() -> designs.forEach(design -> design.onFile(file)));
    }

    private void deliver(Reference reference, Message message) {
        onceOrTwice(() -> designs.get(reference.payout()).onMessage(reference, message));
    }

    private void onceOrTwice(Runnable delivery) {
        delivery.run();
        Dice dice = dice("again", deliveries++);
        if (dice.chance(faults.deliveredTwice())) {
            scheduler.after(dice.upTo(Duration.ofHours(1)), delivery);
        }
    }

    /** The world as one payout sees it. */
    private final class View implements Design.World {

        private final int payout;

        private View(int payout) {
            this.payout = payout;
        }

        @Override
        public Instant now() {
            return scheduler.now();
        }

        @Override
        public void after(Duration delay, Runnable action) {
            scheduler.after(delay, action);
        }

        @Override
        public void send(SimulatedBank.Request<Reference> request) {
            Reference reference = request.reference();
            sent.add(new Contact(reference, now()));
            int time = timesSent.merge(reference, 1, Integer::sum);
            Dice dice = dice("send", reference.payout(), reference.attempt(), time);
            double roll = dice.roll();
            if (roll < faults.crashBeforeCall()) {
                log(reference + ": gateway crashes before the call");
                return;
            }
            roll -= faults.crashBeforeCall();
            if (roll < faults.tooLateToSend()) {
                scheduler.after(Duration.ofMinutes(1), () -> deliver(reference, new Message.NotSent()));
                return;
            }
            roll -= faults.tooLateToSend();
            Duration travel = faults.travelTime(roll, dice).orElse(null);
            if (travel == null) {
                log(reference + ": request is lost");
                return;
            }
            scheduler.after(travel, () -> {
                log(reference + ": request reaches the bank");
                bank.receive(request, dice)
                        .ifPresent(reply -> scheduler.after(
                                reply.after(), () -> deliver(reference, new Message.FromBank(reply.answer()))));
            });
        }

        @Override
        public void ask(Reference reference, Consumer<Optional<Answer>> onAnswer) {
            asked.add(new Contact(reference, now()));
            int time = timesAsked.merge(reference, 1, Integer::sum);
            Dice dice = SimulatedWorld.this.dice("ask", reference.payout(), reference.attempt(), time);
            if (!dice.chance(faults.checkFails())) {
                onAnswer.accept(bank.find(reference));
            }
        }

        @Override
        public Dice dice(String question, long... details) {
            long[] all = new long[details.length + 1];
            all[0] = payout;
            System.arraycopy(details, 0, all, 1, details.length);
            return SimulatedWorld.this.dice(question, all);
        }

        @Override
        public void log(String event) {
            log.accept(scheduler.now().atZone(SimulatedBank.ZONE).toLocalDateTime() + "  " + event);
        }
    }
}

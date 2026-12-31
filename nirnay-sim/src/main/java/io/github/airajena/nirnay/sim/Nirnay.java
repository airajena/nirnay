package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Attempt;
import io.github.airajena.nirnay.core.BankProfile;
import io.github.airajena.nirnay.core.Books;
import io.github.airajena.nirnay.core.Decisions;
import io.github.airajena.nirnay.core.Fact;
import io.github.airajena.nirnay.core.Fact.Returned;
import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Fact.Settled;
import io.github.airajena.nirnay.core.Fact.Signal;
import io.github.airajena.nirnay.core.Moment;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.NextAction;
import io.github.airajena.nirnay.core.Payout;
import io.github.airajena.nirnay.core.Resolution;
import io.github.airajena.nirnay.core.Resolver;
import io.github.airajena.nirnay.core.ReviewReason;
import io.github.airajena.nirnay.core.Ruling;
import io.github.airajena.nirnay.sim.bank.Answer;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Dice;
import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One payout under the rules of {@code nirnay-core}. This class is what the two services will be later, without a
 * database, messages or threads: it stores facts, evaluates them, posts the difference and carries out the next action.
 */
final class Nirnay implements Design {

    static final Duration DEADLINE = Duration.ofHours(30);

    private static final Duration RETRY_WINDOW = DEADLINE.minusHours(6);
    /** If nothing was sent, the bank is probably in trouble. Give it time before the next attempt. */
    private static final List<Duration> PAUSE_AFTER_NOT_SENT = List.of(Duration.ofMinutes(1), Duration.ofMinutes(5));

    private static final Resolver RESOLVER = new Resolver(3);

    /** What all payouts at one bank share. */
    record Bank(BankProfile profile, RiskLimit riskLimit, Ledger ledger, Judgement judgement) {

        static Bank of(BankType type, RiskLimit riskLimit) {
            return new Bank(type.profile(), riskLimit, new Ledger(), Judgement.SOUND);
        }

        /**
         * The rival "hold and wait": the same careful rules, but it never trusts "not found" and never refunds in
         * doubt. Sharing the code makes sure that nothing else differs.
         */
        static Bank holdAndWait(BankType type) {
            BankProfile known = type.profile();
            BankProfile distrusted =
                    new BankProfile(false, known.sendValidFor(), known.notFoundMargin(), known.maxWander());
            return new Bank(distrusted, new RiskLimit(Money.ZERO), new Ledger(), Judgement.SOUND);
        }
    }

    private static final class StoredAttempt {
        private final Reference reference;
        private final Instant createdAt;
        private final Set<Fact> facts = new LinkedHashSet<>();
        private @Nullable Instant provenNotSentAt;

        private StoredAttempt(Reference reference, Instant createdAt) {
            this.reference = reference;
            this.createdAt = createdAt;
        }

        private Attempt view() {
            return Attempt.of(facts);
        }

        private boolean isListed() {
            return facts.stream().anyMatch(fact -> !(fact instanceof Signal));
        }
    }

    private final int payout;
    private final Money amount;
    private final Bank bank;
    private final World world;

    private final List<StoredAttempt> attempts = new ArrayList<>();
    private final Set<LocalDate> loadedFiles = new HashSet<>();
    private Decisions decisions = Decisions.NONE;
    private Books posted = Books.EMPTY;
    private Instant requestedAt = Instant.MAX;
    private int visits;
    private boolean visitPlanned;

    private boolean refundedInDoubt;
    private @Nullable Instant customerServedAt;
    private @Nullable Instant outcomeKnownAt;

    Nirnay(int payout, Money amount, Bank bank, World world) {
        this.payout = payout;
        this.amount = amount;
        this.bank = bank;
        this.world = world;
    }

    @Override
    public void start() {
        requestedAt = world.now();
        world.after(DEADLINE, this::evaluate);
        evaluate();
    }

    @Override
    public void onMessage(Reference reference, Message message) {
        StoredAttempt attempt = attempts.get(reference.attempt());
        switch (message) {
            case Message.FromBank(Answer answer) -> learn(attempt, answer.asFact());
            case Message.NotSent() -> {
                if (attempt.provenNotSentAt == null) {
                    attempt.provenNotSentAt = world.now();
                }
                learn(attempt, Signal.NOT_SENT);
            }
        }
    }

    @Override
    public void onFile(BankFile file) {
        if (!bank.judgement().canBeLoaded(file) || !loadedFiles.add(file.date())) {
            return;
        }
        for (SimulatedBank.Row<Reference> row : file.rows()) {
            if (row.reference().payout() == payout) {
                learn(attempts.get(row.reference().attempt()), factOf(file.date(), row));
            }
        }
        // Only after all rows: an attempt further down in this file is not absent.
        for (StoredAttempt attempt : List.copyOf(attempts)) {
            if (!attempt.isListed() && isEveryFileLoadedFor(attempt)) {
                learn(attempt, Signal.ABSENT);
            }
        }
    }

    @Override
    public Report report() {
        boolean completed = !decisions.givenBack() && view().isPaid();
        Money moved = posted.balance(Account.BANK).negated();
        return new Report(moved, completed, customerServedAt, outcomeKnownAt, refundedInDoubt);
    }

    /** Every new fact takes this path. A known fact changes nothing. */
    private void learn(StoredAttempt attempt, Fact fact) {
        if (attempt.facts.add(fact)) {
            world.log(attempt.reference + ": " + fact);
            evaluate();
        }
    }

    /** Design §8, steps 3 to 6. */
    private void evaluate() {
        Resolution resolution;
        do {
            resolution = RESOLVER.resolve(view(), moment());
            postDifference();
        } while (carryOut(resolution.nextAction()));
        noteProgress();
        planVisit(resolution);
    }

    /** Returns whether something changed, so that the payout has to be evaluated again. */
    private boolean carryOut(NextAction action) {
        return switch (action) {
            case WAIT -> false;
            case CREATE_ATTEMPT -> createAttempt();
            case GIVE_BACK -> giveBack("the bank did not pay");
            case REFUND_IN_DOUBT -> {
                if (!bank.judgement().hasRoom(bank.riskLimit(), amount)) {
                    world.log("payout " + payout + ": deadline missed, no room in the risk limit");
                    yield false;
                }
                refundedInDoubt = true;
                yield giveBack("still in doubt at the deadline");
            }
        };
    }

    private boolean giveBack(String reason) {
        world.log("payout " + payout + ": money given back, " + reason);
        decisions = decisions.giveBack();
        return true;
    }

    private boolean createAttempt() {
        Duration pause = pauseBeforeNextAttempt();
        if (pause.isPositive()) {
            world.after(pause, this::evaluate);
            return false;
        }
        Instant now = world.now();
        StoredAttempt attempt = new StoredAttempt(new Reference(payout, attempts.size()), now);
        attempts.add(attempt);
        for (Duration time : bank.judgement().checkTimes()) {
            world.after(time, () -> check(attempt));
        }
        world.log(attempt.reference + ": created");
        bank.judgement()
                .send(
                        world,
                        new SimulatedBank.Request<>(
                                attempt.reference, amount, bank.profile().sendBefore(now)));
        return true;
    }

    private Duration pauseBeforeNextAttempt() {
        if (attempts.isEmpty()) {
            return Duration.ZERO;
        }
        Instant notSentAt = attempts.getLast().provenNotSentAt;
        if (notSentAt == null) {
            return Duration.ZERO;
        }
        return Duration.between(world.now(), notSentAt.plus(PAUSE_AFTER_NOT_SENT.get(attempts.size() - 1)));
    }

    private void check(StoredAttempt attempt) {
        if (attempt.view().verdict().isInDoubt()) {
            Instant askedAt = world.now();
            world.ask(attempt.reference, answer -> onCheckAnswer(attempt, askedAt, answer));
        }
    }

    private void onCheckAnswer(StoredAttempt attempt, Instant askedAt, Optional<Answer> answer) {
        if (answer.isPresent()) {
            learn(attempt, answer.get().asFact());
            return;
        }
        Instant sendBefore = bank.profile().sendBefore(attempt.createdAt);
        if (bank.judgement().provesNotFound(bank.profile(), sendBefore, askedAt)) {
            learn(attempt, Signal.NOT_FOUND_FINAL);
        }
    }

    private Fact factOf(LocalDate fileDate, SimulatedBank.Row<Reference> row) {
        RowId id = new RowId(fileDate, row.number());
        Money booked = bank.judgement().amountToBook(row, amount);
        return row.debit() ? new Settled(id, booked) : new Returned(id, booked);
    }

    private boolean isEveryFileLoadedFor(StoredAttempt attempt) {
        BankProfile.FileRange files = bank.profile().listedIn(attempt.createdAt, SimulatedBank.ZONE);
        return files.from().datesUntil(files.until().plusDays(1)).allMatch(loadedFiles::contains);
    }

    private void postDifference() {
        Books target = bank.judgement().booksOf(view());
        Map<Account, Money> changes = target.changesFrom(posted);
        if (!changes.isEmpty()) {
            world.log("payout " + payout + ": post " + changes);
            bank.ledger().post(world.now(), payout, changes);
            bank.riskLimit().move(target.moneyAtRisk().minus(posted.moneyAtRisk()));
            posted = target;
        }
    }

    private void noteProgress() {
        Payout payoutNow = view();
        boolean served = payoutNow.isPaid() || decisions.givenBack();
        if (served && customerServedAt == null) {
            customerServedAt = world.now();
        }
        if (!served || payoutNow.isInDoubt()) {
            outcomeKnownAt = null;
        } else if (outcomeKnownAt == null) {
            outcomeKnownAt = world.now();
        }
    }

    /** A case is open while there is a reason for it. Somebody looks at it within a few days. */
    private void planVisit(Resolution resolution) {
        if (!visitPlanned && resolution.reviewReasons().stream().anyMatch(this::canBeSolvedByPerson)) {
            visitPlanned = true;
            Dice dice = world.dice("visit", visits++);
            world.after(dice.between(Duration.ofHours(1), Duration.ofHours(60)), () -> visit(dice));
        }
    }

    /** A missed deadline solves itself with the next file. Until then, a person can only talk to the customer. */
    private boolean canBeSolvedByPerson(ReviewReason reason) {
        return reason != ReviewReason.DEADLINE_MISSED && bank.judgement().opensCase(reason);
    }

    private void visit(Dice dice) {
        visitPlanned = false;
        Resolution resolution = RESOLVER.resolve(view(), moment());
        Set<ReviewReason> reasons = resolution.reviewReasons();
        if (reasons.contains(ReviewReason.NO_FILE_WILL_SETTLE_IT)) {
            for (StoredAttempt attempt : List.copyOf(attempts)) {
                if (attempt.view().ruling() == Ruling.EVIDENCE_CONFLICTS && attempt.facts.contains(Signal.ABSENT)) {
                    learn(attempt, Signal.CONFIRMED_NOT_PAID);
                }
            }
        } else if (reasons.contains(ReviewReason.MONEY_AT_RISK) || reasons.contains(ReviewReason.MONEY_OWED)) {
            settle(resolution.books().balance(Account.RISK), dice);
        }
    }

    private void settle(Money risk, Dice dice) {
        if (risk.isPositive() && dice.chance(0.5)) {
            world.log("payout " + payout + ": a person writes off " + risk);
            decisions = decisions.writeOff(risk);
        } else {
            world.log("payout " + payout + ": a person recovers " + risk);
            decisions = decisions.recover(risk);
            bank.ledger().recovered(payout, risk);
        }
        evaluate();
    }

    private Payout view() {
        return new Payout(amount, attempts.stream().map(StoredAttempt::view).toList(), decisions);
    }

    private Moment moment() {
        Instant now = world.now();
        return new Moment(now.isBefore(requestedAt.plus(RETRY_WINDOW)), !now.isBefore(requestedAt.plus(DEADLINE)));
    }
}

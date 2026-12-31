package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.bank.Answer;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What the three simple rivals have in common: a payout is open, paid or failed, and the first good answer decides.
 *
 * <p>They are built with care. They try again after a decline, ignore repeated messages, let the bank's file decide what
 * is still open, and notice returned payments. They do not look again at a payout that is closed.
 */
abstract class SimpleDesign implements Design {

    static final Duration TIMEOUT = Duration.ofSeconds(5);
    static final int MAX_ATTEMPTS = 3;

    private static final Duration REQUEST_VALID_FOR = Duration.ofMinutes(1);
    private static final Duration RETRY_WINDOW = Duration.ofHours(24);

    private enum Outcome {
        OPEN,
        PAID,
        FAILED
    }

    private static final class SentAttempt {
        private final Reference reference;
        private Instant lastSentAt;
        private int timesSent;
        private boolean notPaid;

        private SentAttempt(Reference reference, Instant sentAt) {
            this.reference = reference;
            this.lastSentAt = sentAt;
        }
    }

    protected final World world;

    private final int payout;
    private final Money amount;
    private final List<SentAttempt> attempts = new ArrayList<>();
    private final Set<LocalDate> loadedFiles = new HashSet<>();
    private Instant requestedAt = Instant.MAX;
    private Outcome outcome = Outcome.OPEN;
    private boolean retryIsPointless;
    private boolean refundedInDoubt;
    private @Nullable Reference paidBy;
    private @Nullable Instant closedAt;

    SimpleDesign(int payout, Money amount, World world) {
        this.payout = payout;
        this.amount = amount;
        this.world = world;
    }

    /** Nothing was heard within five seconds. This is where the rivals differ. */
    protected abstract void onSilence(Reference reference);

    @Override
    public final void start() {
        requestedAt = world.now();
        createAttempt();
    }

    @Override
    public final void onMessage(Reference reference, Message message) {
        switch (message) {
            case Message.FromBank(Answer answer) -> onAnswer(reference, answer);
            case Message.NotSent() -> {
                // Of two requests with the same reference, the other one may still be on its way.
                if (attempts.get(reference.attempt()).timesSent == 1) {
                    onNotPaid(reference);
                }
            }
        }
    }

    protected final void onAnswer(Reference reference, Answer answer) {
        switch (answer) {
            case PAID -> {
                if (outcome == Outcome.OPEN) {
                    paidBy = reference;
                    close(Outcome.PAID);
                }
            }
            case DECLINED -> onNotPaid(reference);
            case REFUSED -> {
                retryIsPointless = true;
                onNotPaid(reference);
            }
        }
    }

    @Override
    public final void onFile(BankFile file) {
        if (!file.isComplete() || !loadedFiles.add(file.date())) {
            return;
        }
        Set<Reference> listed = new HashSet<>();
        for (SimulatedBank.Row<Reference> row : file.rows()) {
            listed.add(row.reference());
            if (row.reference().payout() != payout) {
                continue;
            }
            if (row.debit()) {
                onAnswer(row.reference(), Answer.PAID);
            } else if (row.reference().equals(paidBy)) {
                outcome = Outcome.FAILED;
            }
        }
        for (SentAttempt attempt : List.copyOf(attempts)) {
            if (!listed.contains(attempt.reference) && isEveryFileLoadedFor(attempt)) {
                onNotPaid(attempt.reference);
            }
        }
    }

    @Override
    public final Report report() {
        boolean paid = outcome == Outcome.PAID;
        return new Report(paid ? amount : Money.ZERO, paid, closedAt, closedAt, refundedInDoubt);
    }

    protected final boolean isStillWaitingFor(Reference reference) {
        return outcome == Outcome.OPEN && !attempts.get(reference.attempt()).notPaid;
    }

    protected final boolean canTryAgain() {
        return attempts.size() < MAX_ATTEMPTS
                && !retryIsPointless
                && world.now().isBefore(requestedAt.plus(RETRY_WINDOW));
    }

    protected final void createAttempt() {
        Reference reference = new Reference(payout, attempts.size());
        attempts.add(new SentAttempt(reference, world.now()));
        send(reference);
        world.after(TIMEOUT, () -> {
            if (isStillWaitingFor(reference)) {
                onSilence(reference);
            }
        });
    }

    protected final void send(Reference reference) {
        Instant now = world.now();
        SentAttempt attempt = attempts.get(reference.attempt());
        attempt.lastSentAt = now;
        attempt.timesSent++;
        world.send(new SimulatedBank.Request<>(reference, amount, now.plus(REQUEST_VALID_FOR)));
    }

    protected final void refundInDoubt() {
        refundedInDoubt = true;
        close(Outcome.FAILED);
    }

    private void onNotPaid(Reference reference) {
        if (!isStillWaitingFor(reference)) {
            return;
        }
        attempts.get(reference.attempt()).notPaid = true;
        if (attempts.stream().allMatch(attempt -> attempt.notPaid)) {
            if (canTryAgain()) {
                createAttempt();
            } else {
                close(Outcome.FAILED);
            }
        }
    }

    private void close(Outcome result) {
        outcome = result;
        closedAt = world.now();
    }

    private boolean isEveryFileLoadedFor(SentAttempt attempt) {
        LocalDate from = LocalDate.ofInstant(requestedAt, SimulatedBank.ZONE);
        LocalDate until = LocalDate.ofInstant(attempt.lastSentAt.plus(BankType.MAX_WANDER), SimulatedBank.ZONE);
        return from.datesUntil(until.plusDays(1)).allMatch(loadedFiles::contains);
    }
}

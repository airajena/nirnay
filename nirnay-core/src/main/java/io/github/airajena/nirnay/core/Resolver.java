package io.github.airajena.nirnay.core;

import io.github.airajena.nirnay.core.Fact.Signal;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Turns everything we know about a payout into what the books should say and what has to happen next. */
public final class Resolver {

    private final int maxAttempts;

    public Resolver(int maxAttempts) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("at least one attempt is needed, not " + maxAttempts);
        }
        this.maxAttempts = maxAttempts;
    }

    public Resolution resolve(Payout payout, Moment moment) {
        Books books = Books.target(payout);
        Set<ReviewReason> reasons = reviewReasons(payout, books, moment);
        return new Resolution(
                status(payout, reasons),
                isProvisional(payout),
                books,
                nextAction(payout, moment),
                Collections.unmodifiableSet(reasons));
    }

    /** Design §6. The order of the questions matters: doubt comes before everything that could send money again. */
    private NextAction nextAction(Payout payout, Moment moment) {
        if (payout.decisions().givenBack() || payout.isPaid()) {
            return NextAction.WAIT;
        }
        if (payout.isInDoubt()) {
            return moment.deadlinePassed() ? NextAction.REFUND_IN_DOUBT : NextAction.WAIT;
        }
        // From here on, every attempt is proven not paid or returned (G1).
        List<Attempt> attempts = payout.attempts();
        boolean retryIsPointless = attempts.stream().anyMatch(Resolver::rulesOutRetry);
        boolean retryIsPossible = attempts.size() < maxAttempts && moment.canStillRetry();
        return retryIsPossible && !retryIsPointless ? NextAction.CREATE_ATTEMPT : NextAction.GIVE_BACK;
    }

    private static boolean rulesOutRetry(Attempt attempt) {
        return attempt.verdict() == Verdict.RETURNED
                || attempt.has(Signal.REFUSED)
                || attempt.has(Signal.CONFIRMED_NOT_PAID);
    }

    private static Set<ReviewReason> reviewReasons(Payout payout, Books books, Moment moment) {
        EnumSet<ReviewReason> reasons = EnumSet.noneOf(ReviewReason.class);
        if (payout.attempts().stream().anyMatch(Attempt::isDeadEnd)) {
            reasons.add(ReviewReason.NO_FILE_WILL_SETTLE_IT);
        }
        if (payout.isInDoubt()) {
            boolean stillHolding = !payout.decisions().givenBack() && !payout.isPaid();
            if (moment.deadlinePassed() && stillHolding) {
                reasons.add(ReviewReason.DEADLINE_MISSED);
            }
            return reasons;
        }
        Money risk = books.balance(Account.RISK);
        if (risk.isPositive()) {
            reasons.add(ReviewReason.MONEY_AT_RISK);
        } else if (risk.isNegative()) {
            reasons.add(ReviewReason.MONEY_OWED);
        }
        return reasons;
    }

    private static Status status(Payout payout, Set<ReviewReason> reasons) {
        if (payout.decisions().givenBack()) {
            if (payout.isPaid() || payout.isInDoubt()) {
                return Status.REFUNDED;
            }
            boolean returned = payout.attempts().stream().anyMatch(attempt -> attempt.verdict() == Verdict.RETURNED);
            return returned ? Status.RETURNED : Status.FAILED;
        }
        if (payout.isPaid()) {
            return Status.PAID;
        }
        return reasons.isEmpty() ? Status.PROCESSING : Status.IN_REVIEW;
    }

    private static boolean isProvisional(Payout payout) {
        boolean decided = payout.decisions().givenBack() || payout.isPaid();
        return !decided
                || payout.isInDoubt()
                || payout.attempts().stream().anyMatch(attempt -> attempt.ruling() == Ruling.BANK_REPORTED_SUCCESS);
    }
}

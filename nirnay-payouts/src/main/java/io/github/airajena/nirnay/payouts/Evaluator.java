package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Attempt;
import io.github.airajena.nirnay.core.BankProfile;
import io.github.airajena.nirnay.core.Fact;
import io.github.airajena.nirnay.core.NextAction;
import io.github.airajena.nirnay.core.Payout;
import io.github.airajena.nirnay.core.Resolution;
import io.github.airajena.nirnay.core.Resolver;
import io.github.airajena.nirnay.messaging.Ids;
import io.github.airajena.nirnay.messaging.Message;
import io.github.airajena.nirnay.messaging.Outbox;
import io.github.airajena.nirnay.messaging.Topics;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Steps 3 to 6 of the one transaction (design §8): read everything we know about a payout, let the rules judge it, and
 * carry out the next action until there is nothing left to do. Then open or close its case, and post the difference.
 *
 * <p>The caller holds the lock on the payout.
 */
@Component
class Evaluator {

    private final PayoutStore payouts;
    private final EvidenceStore evidence;
    private final BookStore books;
    private final BankStore banks;
    private final CaseStore cases;
    private final TimerStore timers;
    private final Outbox outbox;
    private final PayoutRules rules;
    private final PayoutMetrics metrics;
    private final Resolver resolver;

    Evaluator(
            PayoutStore payouts,
            EvidenceStore evidence,
            BookStore books,
            BankStore banks,
            CaseStore cases,
            TimerStore timers,
            Outbox outbox,
            PayoutRules rules,
            PayoutMetrics metrics) {
        this.payouts = payouts;
        this.evidence = evidence;
        this.books = books;
        this.banks = banks;
        this.cases = cases;
        this.timers = timers;
        this.outbox = outbox;
        this.rules = rules;
        this.metrics = metrics;
        this.resolver = new Resolver(rules.maxAttempts());
    }

    void evaluate(StoredPayout payout, Instant now) {
        Resolution resolution;
        List<StoredAttempt> attempts;
        do {
            attempts = payouts.attemptsOf(payout.id());
            resolution = resolver.resolve(view(payout, attempts), rules.momentAt(now, payout.refundDeadline()));
        } while (carryOut(resolution.nextAction(), payout, attempts, now));
        cases.setReasons(payout, resolution.reviewReasons(), now);
        payouts.updateStatus(payout.id(), resolution.status(), resolution.provisional());
        if (resolution.status() != payout.status()) {
            metrics.statusChanged(payout.bankCode(), resolution.status());
        }
        // Once, so that every transaction locks the account before the bank's risk. And last, because all payouts of a
        // customer share the account, and it stays locked until the commit.
        books.post(payout, books.booksOf(payout.id()), resolution.books(), now);
    }

    /** Returns whether something changed, so that the payout has to be evaluated again. */
    private boolean carryOut(NextAction action, StoredPayout payout, List<StoredAttempt> attempts, Instant now) {
        return switch (action) {
            case CREATE_ATTEMPT -> createAttempt(payout, attempts, now);
            case GIVE_BACK -> giveBack(payout, "no attempt was paid", now);
            // Without room the money stays held and a case opens. Everything new we learn leads here again.
            case REFUND_IN_DOUBT ->
                books.hasRoomForRefund(payout) && giveBack(payout, "refund deadline, outcome unknown", now);
            case WAIT -> false;
        };
    }

    /** Stores the attempt and the command to send it in one transaction, so there is never one without the other. */
    private boolean createAttempt(StoredPayout payout, List<StoredAttempt> earlier, Instant now) {
        Instant notBefore = earliestNextAttempt(earlier);
        if (now.isBefore(notBefore)) {
            timers.planRetry(payout.id(), notBefore);
            return false;
        }
        StoredAttempt attempt = newAttempt(payout, earlier.size() + 1, now);
        payouts.insertAttempt(attempt);
        outbox.add(
                Topics.BANK_COMMANDS,
                new Message.SendPayment(
                        payout.id(),
                        attempt.id(),
                        attempt.number(),
                        attempt.bankCode(),
                        attempt.bankReference(),
                        payout.amount().paise(),
                        payout.beneficiaryToken(),
                        attempt.sendBefore(),
                        payout.refundDeadline()),
                now);
        return true;
    }

    /** If nothing was sent, the bank is probably in trouble. So the next attempt has to wait a little. */
    private Instant earliestNextAttempt(List<StoredAttempt> earlier) {
        if (earlier.isEmpty()) {
            return Instant.MIN;
        }
        return evidence.notSentAt(earlier.getLast().id())
                .map(at -> at.plus(rules.pausesAfterNotSent().get(earlier.size() - 1)))
                .orElse(Instant.MIN);
    }

    private boolean giveBack(StoredPayout payout, String rule, Instant now) {
        return evidence.insertIfNew(new StoredDecision(
                payout.id(), StoredDecision.Kind.GIVEN_BACK, payout.amount(), "given-back", rule, null, now));
    }

    private StoredAttempt newAttempt(StoredPayout payout, int number, Instant now) {
        BankStore.VersionedProfile current = banks.currentProfile(payout.bankCode())
                .orElseThrow(() -> new IllegalStateException("no profile for " + payout.bankCode()));
        BankProfile profile = current.profile();
        return new StoredAttempt(
                Ids.next(now),
                payout.id(),
                number,
                payout.bankCode(),
                current.version(),
                "nir-" + payout.id() + "-" + number,
                profile.sendBefore(now),
                profile.listedIn(now, rules.bankZone()),
                now);
    }

    private Payout view(StoredPayout payout, List<StoredAttempt> attempts) {
        List<StoredFact> facts = evidence.factsOf(payout.id());
        List<Attempt> views =
                attempts.stream().map(attempt -> view(attempt.id(), facts)).toList();
        return new Payout(payout.amount(), views, StoredDecision.sum(evidence.decisionsOf(payout.id())));
    }

    static Attempt view(UUID attemptId, List<StoredFact> facts) {
        List<Fact> proofs = new ArrayList<>();
        for (StoredFact fact : facts) {
            if (fact.attemptId().equals(attemptId)) {
                fact.proof().ifPresent(proofs::add);
            }
        }
        return Attempt.of(proofs);
    }
}

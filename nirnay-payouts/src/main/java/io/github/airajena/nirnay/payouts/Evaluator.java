package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Attempt;
import io.github.airajena.nirnay.core.BankProfile;
import io.github.airajena.nirnay.core.Fact;
import io.github.airajena.nirnay.core.NextAction;
import io.github.airajena.nirnay.core.Payout;
import io.github.airajena.nirnay.core.Resolution;
import io.github.airajena.nirnay.core.Resolver;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Steps 3 to 6 of the one transaction (design §8): read everything we know about a payout, let the rules judge it, post
 * the difference, and carry out the next action until there is nothing left to do.
 *
 * <p>The caller holds the lock on the payout.
 */
@Component
class Evaluator {

    private final PayoutStore payouts;
    private final EvidenceStore evidence;
    private final BookStore books;
    private final BankStore banks;
    private final PayoutRules rules;
    private final Resolver resolver;

    Evaluator(PayoutStore payouts, EvidenceStore evidence, BookStore books, BankStore banks, PayoutRules rules) {
        this.payouts = payouts;
        this.evidence = evidence;
        this.books = books;
        this.banks = banks;
        this.rules = rules;
        this.resolver = new Resolver(rules.maxAttempts());
    }

    void evaluate(StoredPayout payout, Instant now) {
        Resolution resolution;
        List<StoredAttempt> attempts;
        do {
            attempts = payouts.attemptsOf(payout.id());
            resolution = resolver.resolve(view(payout, attempts), rules.momentAt(now, payout.refundDeadline()));
            books.post(payout, books.booksOf(payout.id()), resolution.books(), now);
        } while (carryOut(resolution.nextAction(), payout, attempts, now));
        payouts.updateStatus(payout.id(), resolution.status(), resolution.provisional());
    }

    /** Returns whether something changed, so that the payout has to be evaluated again. */
    private boolean carryOut(NextAction action, StoredPayout payout, List<StoredAttempt> attempts, Instant now) {
        return switch (action) {
            case CREATE_ATTEMPT -> {
                payouts.insertAttempt(newAttempt(payout, attempts.size() + 1, now));
                yield true;
            }
            case GIVE_BACK -> giveBack(payout, "no attempt was paid", now);
            // Refunds in doubt come with milestone M8. Until then the money stays held.
            case WAIT, REFUND_IN_DOUBT -> false;
        };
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

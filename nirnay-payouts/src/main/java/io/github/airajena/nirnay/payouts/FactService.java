package io.github.airajena.nirnay.payouts;

import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Takes in what we learn about an attempt. */
@Service
public class FactService {

    private final TransactionTemplate transaction;
    private final PayoutStore payouts;
    private final EvidenceStore evidence;
    private final Evaluator evaluator;
    private final Clock clock;

    FactService(
            TransactionTemplate transaction,
            PayoutStore payouts,
            EvidenceStore evidence,
            Evaluator evaluator,
            Clock clock) {
        this.transaction = transaction;
        this.payouts = payouts;
        this.evidence = evidence;
        this.evaluator = evaluator;
        this.clock = clock;
    }

    /** Stores the fact and brings the payout up to date. A fact that we know already changes nothing. */
    public void learn(StoredFact fact) {
        StoredAttempt attempt = payouts.findAttempt(fact.attemptId())
                .orElseThrow(() -> new IllegalArgumentException("unknown attempt " + fact.attemptId()));
        transaction.executeWithoutResult(_ -> {
            StoredPayout payout = payouts.lock(attempt.payoutId());
            if (evidence.insertIfNew(fact) && !fact.kind().isHistoryOnly()) {
                evaluator.evaluate(payout, Times.now(clock));
            }
        });
    }
}

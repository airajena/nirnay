package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.messaging.Message;
import io.github.airajena.nirnay.messaging.Outbox;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.messaging.Topics;
import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Takes in what we learn about an attempt. */
@Service
public class FactService {

    private final TransactionTemplate transaction;
    private final PayoutStore payouts;
    private final EvidenceStore evidence;
    private final Evaluator evaluator;
    private final Outbox outbox;
    private final Clock clock;

    FactService(
            TransactionTemplate transaction,
            PayoutStore payouts,
            EvidenceStore evidence,
            Evaluator evaluator,
            Outbox outbox,
            Clock clock) {
        this.transaction = transaction;
        this.payouts = payouts;
        this.evidence = evidence;
        this.evaluator = evaluator;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** Stores the fact and brings the payout up to date. A fact that we know already changes nothing. */
    public void learn(StoredFact fact) {
        StoredAttempt attempt = payouts.findAttempt(fact.attemptId())
                .orElseThrow(() -> new IllegalArgumentException("unknown attempt " + fact.attemptId()));
        transaction.executeWithoutResult(_ -> {
            StoredPayout payout = payouts.lock(attempt.payoutId());
            boolean wasInDoubt = isInDoubt(attempt);
            if (evidence.insertIfNew(fact) && !fact.kind().isHistoryOnly()) {
                Instant now = Times.now(clock);
                evaluator.evaluate(payout, now);
                if (wasInDoubt && !isInDoubt(attempt)) {
                    outbox.add(Topics.BANK_COMMANDS, new Message.StopChecks(attempt.id()), now);
                }
            }
        });
    }

    private boolean isInDoubt(StoredAttempt attempt) {
        return Evaluator.view(attempt.id(), evidence.factsOf(attempt.payoutId()))
                .verdict()
                .isInDoubt();
    }
}

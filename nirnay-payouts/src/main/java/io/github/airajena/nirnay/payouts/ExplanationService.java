package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Books;
import io.github.airajena.nirnay.core.Ruling;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Answers why a payout has its status (FR-5). */
@Service
public class ExplanationService {

    /** Everything that led to the status. */
    public record Explanation(
            StoredPayout payout,
            List<ExplainedAttempt> attempts,
            List<StoredDecision> decisions,
            Books books,
            Optional<ReviewCase> openCase) {}

    /**
     * One attempt and the rule that decided its verdict.
     *
     * @param history all messages about the attempt, also those that prove nothing
     */
    public record ExplainedAttempt(StoredAttempt attempt, Ruling ruling, List<StoredFact> history) {}

    private final TransactionTemplate snapshot;
    private final PayoutStore payouts;
    private final EvidenceStore evidence;
    private final BookStore books;
    private final CaseStore cases;

    ExplanationService(
            PlatformTransactionManager transactions,
            PayoutStore payouts,
            EvidenceStore evidence,
            BookStore books,
            CaseStore cases) {
        // All statements see the same moment. Otherwise a fact in between would make the answer contradict itself.
        this.snapshot = new TransactionTemplate(transactions);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshot.setReadOnly(true);
        this.payouts = payouts;
        this.evidence = evidence;
        this.books = books;
        this.cases = cases;
    }

    public Optional<Explanation> explain(UUID payoutId) {
        return snapshot.execute(_ -> payouts.find(payoutId).map(this::explain));
    }

    private Explanation explain(StoredPayout payout) {
        List<StoredFact> facts = evidence.factsOf(payout.id());
        List<ExplainedAttempt> attempts = payouts.attemptsOf(payout.id()).stream()
                .map(attempt -> explain(attempt, facts))
                .toList();
        return new Explanation(
                payout,
                attempts,
                evidence.decisionsOf(payout.id()),
                books.booksOf(payout.id()),
                cases.findOpen(payout.id()));
    }

    private static ExplainedAttempt explain(StoredAttempt attempt, List<StoredFact> facts) {
        List<StoredFact> history = facts.stream()
                .filter(fact -> fact.attemptId().equals(attempt.id()))
                .toList();
        return new ExplainedAttempt(attempt, Evaluator.view(attempt.id(), facts).ruling(), history);
    }
}

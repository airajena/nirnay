package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.ReviewReason;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.ReviewCase.Subject;
import io.github.airajena.nirnay.payouts.StoredResolution.Action;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** What people see and do when the rules alone cannot finish something (FR-32, FR-42, FR-43). */
@Service
public class ReviewService {

    /**
     * What a person wants to do about a case.
     *
     * @param amount only for actions that move money. It can be a part of what is open
     */
    public record Order(
            long caseId,
            String idempotencyKey,
            Action action,
            @Nullable Money amount,
            @Nullable String note,
            String operator) {

        RequestHash hash() {
            return RequestHash.of(action, amount == null ? "" : amount.paise(), note == null ? "" : note);
        }
    }

    /** What became of an order. */
    public sealed interface Outcome {

        /** Now, or by an earlier request with the same key. */
        record Done(ReviewCase reviewCase) implements Outcome {}

        record UnknownCase() implements Outcome {}

        /** The operator used this key for something different. */
        record KeyReused() implements Outcome {}

        /** The case is closed, has another reason, or less money is open. */
        record NotAllowedNow(String why) implements Outcome {}
    }

    private final TransactionTemplate transaction;
    private final CaseStore cases;
    private final PayoutStore payouts;
    private final EvidenceStore evidence;
    private final BookStore books;
    private final Evaluator evaluator;
    private final Clock clock;

    ReviewService(
            TransactionTemplate transaction,
            CaseStore cases,
            PayoutStore payouts,
            EvidenceStore evidence,
            BookStore books,
            Evaluator evaluator,
            Clock clock) {
        this.transaction = transaction;
        this.cases = cases;
        this.payouts = payouts;
        this.evidence = evidence;
        this.books = books;
        this.evaluator = evaluator;
        this.clock = clock;
    }

    /**
     * Books a file row that belongs to no payout. Money moved, so our books follow the bank even if nobody knows why
     * (G2).
     *
     * @param change what the row did to our account at the bank
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void takeUnexplainedRow(String bankCode, RowId row, Money change, Instant now) {
        books.postUnexplained(bankCode, row, change, now);
        cases.openForRow(bankCode, row, now);
    }

    public Optional<ReviewCase> find(long id) {
        return cases.find(id);
    }

    public List<ReviewCase> list(boolean open, long afterId, int limit) {
        return cases.list(open, afterId, limit);
    }

    public List<StoredResolution> resolutionsOf(long caseId) {
        return cases.resolutionsOf(caseId);
    }

    /**
     * Acts on a case, in the same single transaction as every other change (design §8).
     *
     * @throws InsufficientBalanceException if money should come back from a customer who does not have it any more.
     *     Nothing is stored then
     */
    public Outcome resolve(Order order) {
        return Objects.requireNonNull(transaction.execute(_ -> cases.find(order.caseId())
                .map(found -> resolve(order, found.subject()))
                .orElseGet(Outcome.UnknownCase::new)));
    }

    private Outcome resolve(Order order, Subject subject) {
        StoredPayout payout = switch (subject) {
            // The payout first, like everywhere. Its lock protects its case too.
            case Subject.OfPayout(var id, var _) -> payouts.lock(id);
            case Subject.OfRow _ -> {
                cases.lock(order.caseId());
                yield null;
            }
        };
        for (StoredResolution earlier : cases.resolutionsOf(order.caseId())) {
            if (earlier.requestKey().equals(order.idempotencyKey())) {
                return earlier.requestHash().equals(order.hash()) ? done(order) : new Outcome.KeyReused();
            }
        }
        ReviewCase current = cases.find(order.caseId()).orElseThrow();
        String objection = objectionTo(order, current);
        if (objection != null) {
            return new Outcome.NotAllowedNow(objection);
        }
        Instant now = Times.now(clock);
        cases.insert(new StoredResolution(
                order.caseId(),
                order.idempotencyKey(),
                order.hash(),
                order.action(),
                order.amount(),
                order.note(),
                order.operator(),
                now));
        if (payout != null) {
            act(order, payout, now);
            evaluator.evaluate(payout, now);
        } else {
            books.explain((Subject.OfRow) subject, current.open(), now);
            cases.close(order.caseId(), now);
        }
        return done(order);
    }

    private Outcome done(Order order) {
        return new Outcome.Done(cases.find(order.caseId()).orElseThrow());
    }

    /** Under the lock, because the case can have changed since the person looked at it. */
    private static @Nullable String objectionTo(Order order, ReviewCase current) {
        if (current.closedAt() != null) {
            return "The case is closed.";
        }
        String needed = switch (order.action()) {
            case CONFIRM_NOT_PAID -> ReviewReason.NO_FILE_WILL_SETTLE_IT.name();
            case RECOVER, WRITE_OFF -> ReviewReason.MONEY_AT_RISK.name();
            case PAY_CUSTOMER -> ReviewReason.MONEY_OWED.name();
            case EXPLAIN_ROW -> ReviewCase.UNEXPLAINED_ROW;
        };
        if (!current.reasons().contains(needed)) {
            return "This action needs a case with the reason " + needed + ".";
        }
        Money amount = order.amount();
        if (amount != null && amount.compareTo(absolute(current.open())) > 0) {
            return "The amount is larger than what is open.";
        }
        return null;
    }

    private void act(Order order, StoredPayout payout, Instant now) {
        String key = "case-" + order.caseId() + "/" + order.idempotencyKey();
        switch (order.action()) {
            case CONFIRM_NOT_PAID ->
                payouts.attemptsOf(payout.id()).stream()
                        .filter(attempt -> Evaluator.view(attempt.id(), evidence.factsOf(payout.id()))
                                .isDeadEnd())
                        .forEach(attempt -> evidence.insertIfNew(
                                StoredFact.confirmedNotPaid(attempt.id(), key, order.operator(), now)));
            case RECOVER -> decide(order, payout, StoredDecision.Kind.RECOVERED, amountOf(order), key, now);
            case PAY_CUSTOMER ->
                decide(
                        order,
                        payout,
                        StoredDecision.Kind.RECOVERED,
                        amountOf(order).negated(),
                        key,
                        now);
            case WRITE_OFF -> decide(order, payout, StoredDecision.Kind.WRITTEN_OFF, amountOf(order), key, now);
            case EXPLAIN_ROW -> throw new IllegalStateException("a payout has no row to explain");
        }
    }

    private void decide(
            Order order, StoredPayout payout, StoredDecision.Kind kind, Money amount, String key, Instant now) {
        evidence.insertIfNew(new StoredDecision(payout.id(), kind, amount, key, order.operator(), order.note(), now));
    }

    private static Money amountOf(Order order) {
        return Objects.requireNonNull(order.amount(), "this action moves money");
    }

    private static Money absolute(Money money) {
        return money.isNegative() ? money.negated() : money;
    }
}

package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.messaging.Ids;
import io.github.airajena.nirnay.messaging.Times;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Accepts payouts (FR-1 to FR-4). */
@Service
public class PayoutService {

    /** What a client asks for. */
    public record Order(
            String clientId,
            String idempotencyKey,
            UUID accountId,
            Money amount,
            String bankCode,
            String beneficiaryToken) {

        RequestHash hash() {
            return RequestHash.of(accountId, amount.paise(), bankCode, beneficiaryToken);
        }
    }

    /** What became of an order. */
    public sealed interface Outcome {

        /** Now, or by an earlier request with the same key. */
        record Accepted(StoredPayout payout) implements Outcome {}

        /** It does not exist, or it belongs to somebody else. */
        record UnknownAccount() implements Outcome {}

        record UnknownBank() implements Outcome {}

        /** The client used this key for a different order. */
        record KeyReused() implements Outcome {}
    }

    private final TransactionTemplate transaction;
    private final PayoutStore payouts;
    private final BookStore books;
    private final BankStore banks;
    private final Evaluator evaluator;
    private final TimerStore timers;
    private final PayoutRules rules;
    private final Clock clock;

    PayoutService(
            TransactionTemplate transaction,
            PayoutStore payouts,
            BookStore books,
            BankStore banks,
            Evaluator evaluator,
            TimerStore timers,
            PayoutRules rules,
            Clock clock) {
        this.transaction = transaction;
        this.payouts = payouts;
        this.books = books;
        this.banks = banks;
        this.evaluator = evaluator;
        this.timers = timers;
        this.rules = rules;
        this.clock = clock;
    }

    /**
     * Creates the payout, holds the money and creates the first attempt, all in one transaction. The same order again
     * returns the payout that exists.
     *
     * @throws InsufficientBalanceException if the customer does not have the money. Nothing is stored then, so the same
     *     key can be used again
     */
    public Outcome request(Order order) {
        return Objects.requireNonNull(transaction.execute(_ -> requestInTransaction(order)));
    }

    public Optional<StoredPayout> find(UUID id) {
        return payouts.find(id);
    }

    private Outcome requestInTransaction(Order order) {
        if (!books.belongsTo(order.accountId(), order.clientId())) {
            return new Outcome.UnknownAccount();
        }
        if (banks.currentProfile(order.bankCode()).isEmpty()) {
            return new Outcome.UnknownBank();
        }
        Instant now = Times.now(clock);
        StoredPayout payout = new StoredPayout(
                Ids.next(now),
                order.clientId(),
                order.idempotencyKey(),
                order.hash(),
                order.accountId(),
                order.bankCode(),
                order.amount(),
                order.beneficiaryToken(),
                Status.PROCESSING,
                true,
                now.plus(rules.refundDeadline()),
                now);
        if (payouts.insertIfNew(payout)) {
            timers.planRefundDeadline(payout.id(), payout.refundDeadline());
            // Our own new row is locked until we commit.
            evaluator.evaluate(payout, now);
            return new Outcome.Accepted(payouts.find(payout.id()).orElseThrow());
        }
        StoredPayout earlier = payouts.findByKey(order.clientId(), order.idempotencyKey());
        return earlier.requestHash().equals(order.hash()) ? new Outcome.Accepted(earlier) : new Outcome.KeyReused();
    }
}

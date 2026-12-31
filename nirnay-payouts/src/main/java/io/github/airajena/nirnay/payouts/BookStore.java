package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Books;
import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.messaging.Ids;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.ReviewCase.Subject;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The ledger, and the two balances that are kept beside it: the customer's account and the bank's open risk. */
@Repository
class BookStore {

    /** Only for file rows, so the rules for payouts do not know this account. */
    private static final String UNEXPLAINED = "UNEXPLAINED";

    private final JdbcClient jdbc;

    BookStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The books of one payout as they are now. */
    Books booksOf(UUID payoutId) {
        Books books = Books.EMPTY;
        var balances = jdbc.sql("""
                        SELECT account, sum(delta_paise)::BIGINT AS balance FROM ledger_entry
                         WHERE payout_id = :payout GROUP BY account
                        """)
                .param("payout", payoutId)
                .query((row, _) ->
                        Map.entry(Account.valueOf(row.getString("account")), Money.ofPaise(row.getLong("balance"))))
                .list();
        for (var balance : balances) {
            books = books.with(balance.getKey(), balance.getValue());
        }
        return books;
    }

    /**
     * Posts what is missing between the books as they are and as they should be. Everything happens in the transaction
     * of the caller, so either all of it is visible or nothing.
     *
     * <p>The account comes before the risk. Every transaction keeps this order, so two of them cannot wait for each
     * other (design §8).
     *
     * @throws InsufficientBalanceException if the customer does not have the money
     */
    void post(StoredPayout payout, Books current, Books target, Instant now) {
        Map<Account, Money> changes = target.changesFrom(current);
        if (changes.isEmpty()) {
            return;
        }
        UUID posting = Ids.next(now);
        changes.forEach((account, change) -> insertEntry(posting, payout, account, change, now));
        takeFromCustomer(payout.accountId(), changes.getOrDefault(Account.CUSTOMER, Money.ZERO));
        changeOpenRisk(payout.bankCode(), target.moneyAtRisk().minus(current.moneyAtRisk()));
    }

    /**
     * Whether the bank's risk limit has room for a refund in doubt (FR-40). The answer stays true until the end of the
     * transaction, because nobody else can change the open risk before. So a hundred refunds at the same moment cannot
     * pass the limit together.
     */
    boolean hasRoomForRefund(StoredPayout payout) {
        // NO KEY: new payouts refer to these rows, and they do not have to wait.
        jdbc.sql("SELECT id FROM account WHERE id = :id FOR NO KEY UPDATE")
                .param("id", payout.accountId())
                .query(UUID.class)
                .single();
        return jdbc.sql("""
                        SELECT bank_code FROM bank_risk
                         WHERE bank_code = :bank AND used_paise + :amount <= limit_paise
                           FOR NO KEY UPDATE
                        """)
                .param("bank", payout.bankCode())
                .param("amount", payout.amount().paise())
                .query(String.class)
                .optional()
                .isPresent();
    }

    /** @param change what the row did to our account at the bank */
    void postUnexplained(String bankCode, RowId row, Money change, Instant now) {
        UUID posting = Ids.next(now);
        insertEntry(posting, bankCode, row, "BANK", change, now);
        insertEntry(posting, bankCode, row, UNEXPLAINED, change.negated(), now);
    }

    /** A person knows what the row was, so it becomes a cost. */
    void explain(Subject.OfRow subject, Money open, Instant now) {
        UUID posting = Ids.next(now);
        insertEntry(posting, subject.bankCode(), subject.row(), UNEXPLAINED, open.negated(), now);
        insertEntry(posting, subject.bankCode(), subject.row(), Account.LOSS.name(), open, now);
    }

    /** Foreign accounts look like missing ones, so that an ID reveals nothing. */
    boolean belongsTo(UUID accountId, String clientId) {
        return jdbc.sql("SELECT count(*) FROM account WHERE id = :id AND client_id = :client")
                        .param("id", accountId)
                        .param("client", clientId)
                        .query(Long.class)
                        .single()
                == 1;
    }

    private void insertEntry(UUID posting, StoredPayout payout, Account account, Money change, Instant now) {
        jdbc.sql("""
                INSERT INTO ledger_entry (posting_id, payout_id, bank_code, account, delta_paise, created_at)
                VALUES (:posting, :payout, :bank, :account, :delta, :at)
                """)
                .param("posting", posting)
                .param("payout", payout.id())
                .param("bank", payout.bankCode())
                .param("account", account.name())
                .param("delta", change.paise())
                .param("at", Times.toSql(now))
                .update();
    }

    private void insertEntry(UUID posting, String bankCode, RowId row, String account, Money change, Instant now) {
        jdbc.sql("""
                INSERT INTO ledger_entry (posting_id, bank_code, file_date, row_number, account, delta_paise, created_at)
                VALUES (:posting, :bank, :date, :number, :account, :delta, :now)
                """)
                .param("posting", posting)
                .param("bank", bankCode)
                .param("date", row.fileDate())
                .param("number", row.rowNumber())
                .param("account", account)
                .param("delta", change.paise())
                .param("now", Times.toSql(now))
                .update();
    }

    /** One statement checks and takes, so payouts that run at the same time cannot spend the same money (FR-3). */
    private void takeFromCustomer(UUID accountId, Money amount) {
        if (amount.isZero()) {
            return;
        }
        int updated = jdbc.sql("""
                UPDATE account SET available_paise = available_paise - :amount
                 WHERE id = :id AND available_paise >= :amount
                """)
                .param("amount", amount.paise())
                .param("id", accountId)
                .update();
        if (updated == 0) {
            throw new InsufficientBalanceException();
        }
    }

    private void changeOpenRisk(String bankCode, Money change) {
        if (!change.isZero()) {
            jdbc.sql("UPDATE bank_risk SET used_paise = used_paise + :change WHERE bank_code = :bank")
                    .param("change", change.paise())
                    .param("bank", bankCode)
                    .update();
        }
    }
}

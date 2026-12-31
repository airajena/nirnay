package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Status;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Facts change the verdict, and the books follow (FR-10 to FR-14 on a real database). */
class FactServiceTest extends ServiceTest {

    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2027, 1, 10);

    @Autowired
    private EvidenceStore evidence;

    private Client client;
    private UUID payout;

    @BeforeEach
    void requestPayout() {
        client = newClient(AMOUNT);
        payout = accepted(client.order("k1", AMOUNT)).id();
    }

    @Test
    void aSuccessMovesTheMoneyToTheBank() {
        learn(1, FactKind.SUCCESS);

        assertStatus(Status.PAID, true);
        assertThat(ledger(payout, Account.HOLD)).isEqualTo(Money.ZERO);
        assertThat(ledger(payout, Account.BANK)).isEqualTo(AMOUNT.negated());
        assertThat(balanceOf(client)).isEqualTo(Money.ZERO);
    }

    /** B3: the bank repeats itself. */
    @Test
    void theSameMessageAgainPostsNothing() {
        learn(1, FactKind.SUCCESS);
        long entries = countEntries();

        learn(1, FactKind.SUCCESS);

        assertThat(countEntries()).isEqualTo(entries);
    }

    @Test
    void aDeclineStartsTheNextAttemptUntilNoneIsLeft() {
        learn(1, FactKind.DECLINED);
        assertThat(attemptsOf(payout)).hasSize(2);
        learn(2, FactKind.DECLINED);
        assertThat(attemptsOf(payout)).hasSize(3);
        assertStatus(Status.PROCESSING, true);

        learn(3, FactKind.DECLINED);

        assertStatus(Status.FAILED, false);
        assertThat(balanceOf(client)).isEqualTo(AMOUNT);
        assertThat(ledger(payout, Account.CUSTOMER)).isEqualTo(Money.ZERO);
        assertThat(ledger(payout, Account.HOLD)).isEqualTo(Money.ZERO);
    }

    @Test
    void aRefusalGivesTheMoneyBackAtOnce() {
        learn(1, FactKind.REFUSED);

        assertStatus(Status.FAILED, false);
        assertThat(attemptsOf(payout)).hasSize(1);
        assertThat(balanceOf(client)).isEqualTo(AMOUNT);
    }

    /** The difference to what we asked for is money at risk, and it uses up the bank's limit. */
    @Test
    void theAmountInTheFileWins() {
        Money extra = Money.ofPaise(100);
        Money before = riskUsed();
        learn(1, FactKind.SUCCESS);

        facts.learn(StoredFact.fileRow(attempt(1), FactKind.SETTLED, AMOUNT.plus(extra), new RowId(DAY, 7), NOW));

        assertStatus(Status.PAID, false);
        assertThat(ledger(payout, Account.BANK)).isEqualTo(AMOUNT.plus(extra).negated());
        assertThat(ledger(payout, Account.RISK)).isEqualTo(extra);
        assertThat(riskUsed().minus(before)).isEqualTo(extra);
    }

    @Test
    void aReturnGivesTheMoneyBack() {
        facts.learn(StoredFact.fileRow(attempt(1), FactKind.SETTLED, AMOUNT, new RowId(DAY, 7), NOW));
        facts.learn(StoredFact.fileRow(attempt(1), FactKind.RETURNED, AMOUNT, new RowId(DAY.plusDays(1), 3), NOW));

        assertStatus(Status.RETURNED, false);
        assertThat(balanceOf(client)).isEqualTo(AMOUNT);
        assertThat(ledger(payout, Account.BANK)).isEqualTo(Money.ZERO);
    }

    @Test
    void historyIsStoredButProvesNothing() {
        learn(1, FactKind.TIMEOUT);
        learn(1, FactKind.NOT_FOUND);

        assertStatus(Status.PROCESSING, true);
        assertThat(attemptsOf(payout)).hasSize(1);
        assertThat(owner.sql("SELECT kind FROM fact WHERE attempt_id = ? ORDER BY id")
                        .param(attempt(1))
                        .query(String.class)
                        .list())
                .containsExactly("TIMEOUT", "NOT_FOUND");
        assertThat(evidence.factsOf(payout)).extracting(StoredFact::amount).containsOnlyNulls();
    }

    @Test
    void everyPostingAddsUpToZero() {
        learn(1, FactKind.DECLINED);
        learn(2, FactKind.SUCCESS);
        facts.learn(StoredFact.fileRow(attempt(2), FactKind.SETTLED, AMOUNT, new RowId(DAY, 9), NOW));

        assertThat(owner.sql("""
                        SELECT count(*) FROM (SELECT 1 FROM ledger_entry WHERE payout_id = ?
                                               GROUP BY posting_id HAVING sum(delta_paise) <> 0) AS wrong
                        """).param(payout).query(Long.class).single()).isZero();
    }

    @Test
    void refusesFactsAboutUnknownAttempts() {
        StoredFact fact =
                StoredFact.message(UUID.randomUUID(), FactKind.SUCCESS, StoredFact.Source.CALLBACK, "c-1", NOW);

        assertThatIllegalArgumentException().isThrownBy(() -> facts.learn(fact));
    }

    private void learn(int attempt, FactKind kind) {
        facts.learn(StoredFact.message(attempt(attempt), kind, StoredFact.Source.CALLBACK, "c-" + kind, NOW));
    }

    private UUID attempt(int number) {
        return attemptsOf(payout).get(number - 1);
    }

    private void assertStatus(Status status, boolean provisional) {
        StoredPayout now = payouts.find(payout).orElseThrow();
        assertThat(now.status()).isEqualTo(status);
        assertThat(now.provisional()).isEqualTo(provisional);
    }

    private long countEntries() {
        return owner.sql("SELECT count(*) FROM ledger_entry WHERE payout_id = ?")
                .param(payout)
                .query(Long.class)
                .single();
    }

    private static Money riskUsed() {
        return Money.ofPaise(owner.sql("SELECT used_paise FROM bank_risk WHERE bank_code = ?")
                .param(BANK)
                .query(Long.class)
                .single());
    }
}

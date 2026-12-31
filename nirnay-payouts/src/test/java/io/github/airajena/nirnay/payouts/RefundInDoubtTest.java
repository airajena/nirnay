package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Attempt;
import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.messaging.Outbox;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.random.RandomGenerator;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** FR-40 to FR-42: what happens at the deadline while nobody knows the outcome. */
class RefundInDoubtTest extends ServiceTest {

    private static final RowId ROW = new RowId(LocalDate.of(2027, 1, 10), 1);

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private TimerStore timers;

    @Autowired
    private PayoutStore store;

    @Autowired
    private EvidenceStore evidence;

    @Autowired
    private BankStore banks;

    @Autowired
    private CaseStore cases;

    @Autowired
    private BookStore books;

    @Autowired
    private Outbox outbox;

    @Autowired
    private PayoutRules rules;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Evaluator evaluator;

    @Autowired
    private PayoutMetrics metrics;

    /** Every test has a bank of its own, because the limit belongs to the bank. */
    private final String bank = "BANK_" + UUID.randomUUID();

    private Client client;

    @BeforeEach
    void addClient() {
        client = newClient(Money.ofPaise(1_000_000_000));
        addBank(bank);
    }

    @Test
    void theCustomerGetsTheMoneyBackWhileTheLimitHasRoom() {
        setRiskLimit(bank, AMOUNT);
        StoredPayout first = newPayout("k1");
        StoredPayout second = newPayout("k2");

        runDeadlines();

        assertThat(List.of(now(first).status(), now(second).status()))
                .containsExactlyInAnyOrder(Status.REFUNDED, Status.IN_REVIEW);
        assertThat(openRisk(bank)).isEqualTo(AMOUNT);
        assertThat(balanceOf(client)).isEqualTo(Money.ofPaise(1_000_000_000).minus(AMOUNT));
        StoredPayout refunded = now(first).status() == Status.REFUNDED ? first : second;
        StoredPayout waiting = refunded.equals(first) ? second : first;
        assertThat(cases.findOpen(refunded.id())).isEmpty();
        assertThat(reasonsOf(waiting)).containsExactly("DEADLINE_MISSED");
    }

    @Test
    void aLimitOfZeroSwitchesRefundsInDoubtOff() {
        StoredPayout payout = newPayout("k1");

        runDeadlines();

        assertThat(now(payout).status()).isEqualTo(Status.IN_REVIEW);
        assertThat(ledger(payout.id(), Account.HOLD)).isEqualTo(AMOUNT.negated());
    }

    /** The bank did not pay, so nothing is at risk any more, and the next payout has room again. */
    @Test
    void proofFreesTheLimit() {
        setRiskLimit(bank, AMOUNT);
        StoredPayout payout = newPayout("k1");
        runDeadlines();

        learn(payout, FactKind.ABSENT);

        assertThat(openRisk(bank)).isEqualTo(Money.ZERO);
        assertThat(now(payout).status()).isEqualTo(Status.FAILED);
        assertThat(balanceOf(client)).isEqualTo(Money.ofPaise(1_000_000_000));
    }

    /** The bank paid after all. The room stays taken, because the loss is real now, and a person has to look. */
    @Test
    void aLateRowTurnsTheRefundIntoALoss() {
        setRiskLimit(bank, AMOUNT);
        StoredPayout payout = newPayout("k1");
        runDeadlines();

        facts.learn(StoredFact.fileRow(attempt(payout), FactKind.SETTLED, AMOUNT, ROW, Instant.now()));

        assertThat(now(payout).status()).isEqualTo(Status.REFUNDED);
        assertThat(openRisk(bank)).isEqualTo(AMOUNT);
        assertThat(reasonsOf(payout)).containsExactly("MONEY_AT_RISK");
    }

    /** A case is not a to-do list that somebody has to clean up. */
    @Test
    void aCaseClosesByItselfWhenItsReasonIsGone() {
        StoredPayout payout = newPayout("k1");
        runDeadlines();
        assertThat(reasonsOf(payout)).containsExactly("DEADLINE_MISSED");

        moveDeadlineToNow(payout);
        learn(payout, FactKind.DECLINED);

        assertThat(cases.findOpen(payout.id())).isEmpty();
        assertThat(now(payout).status()).isEqualTo(Status.FAILED);
    }

    /** No room at the deadline. Later there is, and the next thing we learn leads to the refund. */
    @Test
    void aLaterChanceIsUsed() {
        StoredPayout payout = newPayout("k1");
        learn(payout, FactKind.SUCCESS);
        moveDeadlineToNow(payout);
        setRiskLimit(bank, AMOUNT);

        learn(payout, FactKind.ABSENT);

        assertThat(now(payout).status()).isEqualTo(Status.REFUNDED);
        assertThat(reasonsOf(payout)).containsExactly("NO_FILE_WILL_SETTLE_IT");
    }

    /** S8 */
    @RepeatedTest(5)
    void manyRefundsAtOnceCannotPassTheLimitTogether() throws InterruptedException {
        setRiskLimit(bank, AMOUNT.plus(AMOUNT).plus(AMOUNT));

        refundAtOnce(evaluator, 30);

        assertThat(openRisk(bank)).isEqualTo(Money.ofPaise(3 * AMOUNT.paise()));
    }

    /** Many refunds come at once after an outage. Customers who pay meanwhile have nothing to do with them. */
    @Test
    void aRefundDoesNotHoldUpNewPayouts() {
        setRiskLimit(bank, AMOUNT);
        StoredPayout inDoubt = newPayout("k1");
        Client somebodyElse = newClient(AMOUNT);

        StoredPayout other = transaction.execute(_ -> {
            assertThat(books.hasRoomForRefund(inDoubt)).isTrue();
            return CompletableFuture.supplyAsync(() -> accepted(somebodyElse.order("k2", AMOUNT, bank)))
                    .orTimeout(5, TimeUnit.SECONDS)
                    .join();
        });

        assertThat(other).isNotNull();
    }

    /** Otherwise every waiting request of a busy account makes the ones before it slower. */
    @Test
    void aNewPayoutLocksItsAccountOnlyToTakeTheMoney() {
        StoredPayout earlier = newPayout("k1");
        StoredPayout next = new StoredPayout(
                UUID.randomUUID(),
                earlier.clientId(),
                "k2",
                earlier.requestHash(),
                earlier.accountId(),
                earlier.bankCode(),
                earlier.amount(),
                earlier.beneficiaryToken(),
                earlier.status(),
                earlier.provisional(),
                earlier.refundDeadline(),
                earlier.createdAt());

        transaction.executeWithoutResult(_ -> {
            assertThat(store.insertIfNew(next)).isTrue();
            assertThat(owner.sql("SELECT id FROM account WHERE id = ? FOR UPDATE NOWAIT")
                            .param(next.accountId())
                            .query(UUID.class)
                            .single())
                    .isEqualTo(next.accountId());
        });
    }

    /** The planted mistake "look at the limit without a lock". Without it, the test above would prove nothing. */
    @Test
    void withoutTheLockTheLimitIsPassed() throws InterruptedException {
        BookStore careless = new BookStore(jdbc) {
            @Override
            boolean hasRoomForRefund(StoredPayout payout) {
                return jdbc.sql("SELECT used_paise + ? <= limit_paise FROM bank_risk WHERE bank_code = ?")
                        .params(payout.amount().paise(), payout.bankCode())
                        .query(Boolean.class)
                        .single();
            }
        };
        Evaluator wrong = new Evaluator(store, evidence, careless, banks, cases, timers, outbox, rules, metrics);

        Money limit = Money.ZERO;
        for (int i = 0; i < 20 && openRisk(bank).compareTo(limit) <= 0; i++) {
            // Room for exactly one more in every round.
            limit = openRisk(bank).plus(AMOUNT);
            setRiskLimit(bank, limit);
            refundAtOnce(wrong, 30);
        }

        assertThat(openRisk(bank)).isGreaterThan(limit);
    }

    /** FR-41, with facts that arrive in any order and at the same time as refunds. */
    @RepeatedTest(5)
    void theUsedLimitIsAlwaysTheSumOfAllOpenRisk() throws InterruptedException {
        setRiskLimit(bank, Money.ofPaise(5 * AMOUNT.paise()));
        List<StoredPayout> all = Stream.iterate(0, i -> i + 1)
                .limit(12)
                .map(i -> newPayout("k" + i))
                .toList();
        List<FactKind> kinds = List.of(FactKind.SUCCESS, FactKind.DECLINED, FactKind.ABSENT);

        Race.run(12, i -> () -> {
            RandomGenerator random = RandomGenerator.getDefault();
            for (int step = 0; step < 12; step++) {
                StoredPayout payout = all.get(random.nextInt(all.size()));
                switch (random.nextInt(4)) {
                    case 0 -> deadlineOf(payout, evaluator);
                    case 1 -> learn(payout, kinds.get(random.nextInt(kinds.size())));
                    default ->
                        facts.learn(StoredFact.fileRow(
                                attempt(payout),
                                random.nextInt(3) == 0 ? FactKind.RETURNED : FactKind.SETTLED,
                                Money.ofPaise(AMOUNT.paise() + random.nextInt(3) - 1),
                                new RowId(ROW.fileDate(), 1 + random.nextInt(3)),
                                Instant.now()));
                }
            }
            return true;
        });

        Money added = Money.ofPaise(owner.sql("""
                SELECT coalesce(sum(greatest(risk, 0)), 0)::BIGINT
                  FROM (SELECT sum(delta_paise) AS risk FROM ledger_entry
                         WHERE bank_code = ? AND account = 'RISK' GROUP BY payout_id) AS payouts
                """).param(bank).query(Long.class).single());
        assertThat(openRisk(bank)).isEqualTo(added);
        assertThat(all)
                .allSatisfy(payout -> assertThat(cases.findOpen(payout.id()).isPresent())
                        .as("a case is open exactly while money is open or the evidence is stuck")
                        .isEqualTo(needsAPerson(payout)));
    }

    private boolean needsAPerson(StoredPayout payout) {
        boolean stuck = store.attemptsOf(payout.id()).stream()
                .map(attempt -> Evaluator.view(attempt.id(), evidence.factsOf(payout.id())))
                .anyMatch(Attempt::isDeadEnd);
        boolean inDoubt = store.attemptsOf(payout.id()).stream()
                .anyMatch(attempt -> Evaluator.view(attempt.id(), evidence.factsOf(payout.id()))
                        .verdict()
                        .isInDoubt());
        boolean late = now(payout).status() == Status.IN_REVIEW;
        return stuck || late || (!inDoubt && !ledger(payout.id(), Account.RISK).isZero());
    }

    private void refundAtOnce(Evaluator byWhom, int count) throws InterruptedException {
        List<StoredPayout> all = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            all.add(newPayout(UUID.randomUUID().toString()));
        }
        Race.run(count, i -> () -> {
            deadlineOf(all.get(i), byWhom);
            return true;
        });
    }

    private void deadlineOf(StoredPayout payout, Evaluator byWhom) {
        transaction.executeWithoutResult(_ -> byWhom.evaluate(store.lock(payout.id()), payout.refundDeadline()));
    }

    private void runDeadlines() {
        Instant later = Instant.now().plus(rules.refundDeadline()).plus(Duration.ofMinutes(1));
        new TimerWorker(transaction, timers, store, evaluator, Clock.fixed(later, ZoneOffset.UTC)).runDue();
    }

    /** Facts are judged by the real time. */
    private static void moveDeadlineToNow(StoredPayout payout) {
        owner.sql("UPDATE payout SET refund_deadline = now() WHERE id = ?")
                .param(payout.id())
                .update();
    }

    private void learn(StoredPayout payout, FactKind kind) {
        facts.learn(StoredFact.message(attempt(payout), kind, StoredFact.Source.FILE, kind.name(), Instant.now()));
    }

    private StoredPayout newPayout(String key) {
        return accepted(client.order(key, AMOUNT, bank));
    }

    private StoredPayout now(StoredPayout payout) {
        return payouts.find(payout.id()).orElseThrow();
    }

    private List<String> reasonsOf(StoredPayout payout) {
        return cases.findOpen(payout.id()).orElseThrow().reasons();
    }

    private static UUID attempt(StoredPayout payout) {
        return attemptsOf(payout.id()).getFirst();
    }
}

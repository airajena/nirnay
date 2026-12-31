package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Status;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Things that happen because time passes. The tests move the clock, not the real time. */
class TimersTest extends ServiceTest {

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TimerStore timers;

    @Autowired
    private PayoutStore store;

    @Autowired
    private Evaluator evaluator;

    /** Nothing was sent, so the bank is probably in trouble. The next attempt waits a minute, and the one after five. */
    @Test
    void waitsBeforeTheNextAttemptIfNothingWasSent() {
        StoredPayout payout = newPayout();
        Instant now = Instant.now();

        notSent(payout, 1, now);
        assertThat(attemptsOf(payout.id())).hasSize(1);
        workerAt(now.plusSeconds(59)).runDue();
        assertThat(attemptsOf(payout.id())).hasSize(1);
        workerAt(now.plusSeconds(61)).runDue();
        assertThat(attemptsOf(payout.id())).hasSize(2);

        notSent(payout, 2, now.plusSeconds(61));
        workerAt(now.plusSeconds(61 + 299)).runDue();
        assertThat(attemptsOf(payout.id())).hasSize(2);
        workerAt(now.plusSeconds(61 + 301)).runDue();
        assertThat(attemptsOf(payout.id())).hasSize(3);
    }

    @Test
    void theDeadlineEndsAPayoutThatWaitsForItsNextAttempt() {
        StoredPayout payout = newPayout();
        notSent(payout, 1, payout.refundDeadline().minusSeconds(1));
        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo(Status.PROCESSING);

        workerAt(payout.refundDeadline()).runDue();

        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo(Status.FAILED);
    }

    /** S7: two copies of the service look at the same timer. */
    @RepeatedTest(10)
    void aTimerRunsOnceWithManyWorkers() throws InterruptedException {
        List<StoredPayout> all = List.of(newPayout(), newPayout(), newPayout());
        Instant now = Instant.now();
        all.forEach(payout -> notSent(payout, 1, now));

        Race.run(6, _ -> () -> {
            workerAt(now.plusSeconds(90)).runDue();
            return true;
        });

        assertThat(all).allSatisfy(payout -> assertThat(attemptsOf(payout.id())).hasSize(2));
    }

    /** Waiting for a busy payout while holding its timer could end in a deadlock. */
    @Test
    void aBusyPayoutIsLeftForTheNextRound() {
        StoredPayout payout = newPayout();
        Instant now = Instant.now();
        notSent(payout, 1, now);

        transaction.executeWithoutResult(_ -> {
            store.lock(payout.id());
            assertThat(CompletableFuture.runAsync(
                            () -> workerAt(now.plusSeconds(90)).runDue()))
                    .succeedsWithin(Duration.ofSeconds(1));
        });

        assertThat(attemptsOf(payout.id())).hasSize(1);
        workerAt(now.plusSeconds(90)).runDue();
        assertThat(attemptsOf(payout.id())).hasSize(2);
    }

    /** One payout with a problem must not stop the timers of all others. */
    @Test
    void aFailingTimerIsPostponed() {
        StoredPayout broken = newPayout();
        StoredPayout healthy = newPayout();
        Instant now = Instant.now();
        notSent(broken, 1, now);
        notSent(healthy, 1, now.plusSeconds(1));
        PayoutStore failing = new PayoutStore(jdbc) {
            @Override
            StoredPayout lock(UUID id) {
                if (id.equals(broken.id())) {
                    throw new IllegalStateException("planted");
                }
                return super.lock(id);
            }
        };

        worker(failing, now.plusSeconds(90)).runDue();

        assertThat(attemptsOf(healthy.id())).hasSize(2);
        assertThat(attemptsOf(broken.id())).hasSize(1);
        workerAt(now.plusSeconds(151)).runDue();
        assertThat(attemptsOf(broken.id())).hasSize(2);
    }

    private StoredPayout newPayout() {
        return accepted(newClient(AMOUNT).order("k1", AMOUNT));
    }

    private void notSent(StoredPayout payout, int attempt, Instant at) {
        facts.learn(StoredFact.message(
                attemptsOf(payout.id()).get(attempt - 1), FactKind.NOT_SENT, StoredFact.Source.GATEWAY, "expired", at));
    }

    private TimerWorker workerAt(Instant now) {
        return worker(store, now);
    }

    private TimerWorker worker(PayoutStore payoutStore, Instant now) {
        return new TimerWorker(transaction, timers, payoutStore, evaluator, Clock.fixed(now, ZoneOffset.UTC));
    }
}

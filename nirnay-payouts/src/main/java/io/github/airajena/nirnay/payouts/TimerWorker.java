package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.TimerStore.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/** Evaluates payouts again when their time has come. Several copies of the service share the work. */
@Component
class TimerWorker {

    private static final Logger LOG = LoggerFactory.getLogger(TimerWorker.class);
    private static final Duration PAUSE_AFTER_ERROR = Duration.ofMinutes(1);
    private static final Duration KEEP_DONE = Duration.ofDays(7);

    private final TransactionTemplate transaction;
    private final TimerStore timers;
    private final PayoutStore payouts;
    private final Evaluator evaluator;
    private final Clock clock;

    TimerWorker(
            TransactionTemplate transaction, TimerStore timers, PayoutStore payouts, Evaluator evaluator, Clock clock) {
        this.transaction = transaction;
        this.timers = timers;
        this.payouts = payouts;
        this.evaluator = evaluator;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${nirnay.payouts.timers-every:500ms}")
    void runDue() {
        try {
            while (runNext()) {
                // Until none is due.
            }
        } catch (DataAccessException | TransactionException e) {
            LOG.warn("cannot run timers, trying again: {}", e.toString());
        }
    }

    /**
     * Runs one timer in a transaction of its own. "Done" and its effects are committed together, so a crash repeats
     * both or neither.
     */
    boolean runNext() {
        AtomicReference<@Nullable Timer> current = new AtomicReference<>();
        try {
            return Objects.requireNonNull(transaction.execute(_ -> {
                Instant now = Times.now(clock);
                Timer timer = timers.lockNextDue(now).orElse(null);
                if (timer == null) {
                    return false;
                }
                current.set(timer);
                timers.markDone(timer.id(), now);
                evaluator.evaluate(payouts.lock(timer.payoutId()), now);
                return true;
            }));
        } catch (DataAccessException | TransactionException e) {
            throw e;
        } catch (RuntimeException e) {
            Timer timer = current.get();
            if (timer == null) {
                throw e;
            }
            // A mistake of ours in one payout must not stop the timers of all others.
            LOG.error("timer {} of payout {} failed", timer.id(), timer.payoutId(), e);
            timers.postpone(timer.id(), Times.now(clock).plus(PAUSE_AFTER_ERROR));
            return true;
        }
    }

    @Scheduled(fixedDelayString = "1h")
    void deleteOld() {
        timers.deleteDoneBefore(Times.now(clock).minus(KEEP_DONE));
    }
}

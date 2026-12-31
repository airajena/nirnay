package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.gateway.BankClient.Answer;
import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Outbox;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.messaging.Topics;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** Sends every attempt at most once (design §9). */
@Component
class Sender {

    private static final int BATCH = 200;

    private final TransactionTemplate transaction;
    private final SendTaskStore tasks;
    private final CheckTaskStore checks;
    private final BankClient banks;
    private final BankHealth health;
    private final CallLimit limit;
    private final Outbox outbox;
    private final Clock clock;

    Sender(
            TransactionTemplate transaction,
            SendTaskStore tasks,
            CheckTaskStore checks,
            BankClient banks,
            BankHealth health,
            CallLimit limit,
            Outbox outbox,
            Clock clock) {
        this.transaction = transaction;
        this.tasks = tasks;
        this.checks = checks;
        this.banks = banks;
        this.health = health;
        this.limit = limit;
        this.outbox = outbox;
        this.clock = clock;
    }

    /**
     * Takes the next task of a bank. After this it counts as sent, because we may die in the middle of the call.
     *
     * <p>While the bank is down, tasks wait and may expire, which proves that nothing was sent. That is better than
     * thousands of payments with an unknown outcome.
     */
    Optional<SendTask> claim(String bankCode) {
        return Objects.requireNonNull(transaction.execute(status -> {
            Instant now = Times.now(clock);
            BankHealth.State state = health.stateOf(bankCode, now);
            if (state == BankHealth.State.DOWN) {
                return claimAsProbe(bankCode, now, status);
            }
            Optional<SendTask> task = tasks.claim(bankCode, now);
            if (task.isPresent()
                    && state == BankHealth.State.WEAK
                    && !limit.takePermit(bankCode, CallLimit.Kind.SEND)) {
                status.setRollbackOnly();
                return Optional.empty();
            }
            task.ifPresent(claimed -> checks.plan(claimed.attemptId(), now));
            return task;
        }));
    }

    /** Somebody has to find out whether the bank is back. A status check is better, because it can do no harm. */
    private Optional<SendTask> claimAsProbe(String bankCode, Instant now, TransactionStatus status) {
        if (checks.hasProbe(bankCode, now) || !health.takeProbe(bankCode, now)) {
            return Optional.empty();
        }
        Optional<SendTask> task = tasks.claim(bankCode, now);
        task.ifPresentOrElse(claimed -> checks.plan(claimed.attemptId(), now), status::setRollbackOnly);
        return task;
    }

    /** Calls the bank, without holding a transaction. Only for a task that was just claimed. */
    void send(SendTask task) {
        if (!clock.instant().isBefore(task.sendBefore())) {
            // We were slow. Only we could have sent it, and we did not.
            transaction.executeWithoutResult(_ -> giveUp(task, "expired"));
            return;
        }
        Answer answer = banks.pay(task);
        transaction.executeWithoutResult(_ -> {
            if (!answer.reached()) {
                giveUp(task, "no-connection");
            } else {
                if (answer.isFinal()) {
                    tasks.markAnswered(task.attemptId());
                }
                report(task, answer.kind(), BankFact.Source.REPLY, "reply", answer.detail());
            }
            Instant now = Times.now(clock);
            if (answer.isUsable()) {
                health.answered(task.bankCode(), now);
            } else {
                health.failed(task.bankCode(), now);
                limit.failed(task.bankCode(), CallLimit.Kind.SEND);
                // Checks can wait and new payments cannot, so checks make room first.
                limit.failed(task.bankCode(), CallLimit.Kind.CHECK);
            }
        });
    }

    /** Nobody claimed these in time, which proves that they were not sent (FR-21). */
    @Scheduled(fixedDelayString = "${nirnay.gateway.expire-every:1s}")
    void expire() {
        int expired;
        do {
            expired = Objects.requireNonNull(transaction.execute(_ -> {
                List<SendTask> late = tasks.expire(Times.now(clock), BATCH);
                late.forEach(task -> report(task, BankFact.Kind.NOT_SENT, BankFact.Source.GATEWAY, "expired", null));
                return late.size();
            }));
        } while (expired == BATCH);
    }

    private void giveUp(SendTask task, String why) {
        tasks.giveUp(task.attemptId());
        report(task, BankFact.Kind.NOT_SENT, BankFact.Source.GATEWAY, why, null);
    }

    private void report(
            SendTask task, BankFact.Kind kind, BankFact.Source source, String sourceKey, @Nullable String detail) {
        Instant now = Times.now(clock);
        outbox.add(
                Topics.BANK_FACTS,
                new BankFact(
                        task.attemptId(),
                        task.bankCode(),
                        task.bankReference(),
                        kind,
                        source,
                        sourceKey,
                        null,
                        null,
                        now,
                        detail),
                now);
    }
}

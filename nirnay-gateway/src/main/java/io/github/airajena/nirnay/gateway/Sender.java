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
import org.springframework.transaction.support.TransactionTemplate;

/** Sends every attempt at most once (design §9). */
@Component
class Sender {

    private static final int BATCH = 200;

    private final TransactionTemplate transaction;
    private final SendTaskStore tasks;
    private final CheckTaskStore checks;
    private final BankClient banks;
    private final Outbox outbox;
    private final Clock clock;

    Sender(
            TransactionTemplate transaction,
            SendTaskStore tasks,
            CheckTaskStore checks,
            BankClient banks,
            Outbox outbox,
            Clock clock) {
        this.transaction = transaction;
        this.tasks = tasks;
        this.checks = checks;
        this.banks = banks;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** Takes the next task of a bank. After this it counts as sent, because we may die in the middle of the call. */
    Optional<SendTask> claim(String bankCode) {
        return Objects.requireNonNull(transaction.execute(_ -> {
            Instant now = Times.now(clock);
            Optional<SendTask> task = tasks.claim(bankCode, now);
            task.ifPresent(claimed -> checks.plan(claimed.attemptId(), now));
            return task;
        }));
    }

    /** Calls the bank, without holding a transaction. Only for a task that was just claimed. */
    void send(SendTask task) {
        if (!clock.instant().isBefore(task.sendBefore())) {
            // We were slow. Only we could have sent it, and we did not.
            transaction.executeWithoutResult(_ -> {
                tasks.giveUp(task.attemptId());
                report(task, BankFact.Kind.NOT_SENT, BankFact.Source.GATEWAY, "expired", null);
            });
            return;
        }
        Answer answer = banks.pay(task);
        transaction.executeWithoutResult(_ -> {
            if (answer.isFinal()) {
                tasks.markAnswered(task.attemptId());
            }
            report(task, answer.kind(), BankFact.Source.REPLY, "reply", answer.detail());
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

package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.gateway.BankClient.Answer;
import io.github.airajena.nirnay.gateway.CheckTaskStore.Check;
import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Outbox;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.messaging.Topics;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Asks banks what became of an attempt. */
@Component
class Checker {

    private final TransactionTemplate transaction;
    private final CheckTaskStore checks;
    private final BankClient banks;
    private final BankHealth health;
    private final CallLimit limit;
    private final GatewaySettings settings;
    private final Outbox outbox;
    private final Clock clock;

    Checker(
            TransactionTemplate transaction,
            CheckTaskStore checks,
            BankClient banks,
            BankHealth health,
            CallLimit limit,
            GatewaySettings settings,
            Outbox outbox,
            Clock clock) {
        this.transaction = transaction;
        this.health = health;
        this.limit = limit;
        this.settings = settings;
        this.checks = checks;
        this.banks = banks;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** Takes the next check, if the bank works and the shared limit has room. */
    Optional<Check> claim(String bankCode) {
        return Objects.requireNonNull(transaction.execute(status -> {
            Instant now = Times.now(clock);
            boolean down = health.stateOf(bankCode, now) == BankHealth.State.DOWN;
            if (down && !health.takeProbe(bankCode, now)) {
                return Optional.empty();
            }
            Optional<Check> check = down ? checks.claimProbe(bankCode, now) : checks.claim(bankCode, now);
            if (check.isEmpty() ? down : !limit.takePermit(bankCode, CallLimit.Kind.CHECK)) {
                // Give back the unused probe, or the check that has to wait for the next second.
                status.setRollbackOnly();
                return Optional.empty();
            }
            return check;
        }));
    }

    void ask(Check check) {
        // Before the call: the bank can look at its records at any moment after this.
        Instant askedAt = Times.now(clock);
        Answer answer = banks.find(check.bankCode(), check.bankReference());
        Instant now = Times.now(clock);
        transaction.executeWithoutResult(_ -> {
            if (answer.reached()) {
                report(check, answer, askedAt, now);
            } else {
                checks.giveBack(check, now.plus(settings.probeEvery()));
            }
            if (answer.isUsable()) {
                health.answered(check.bankCode(), now);
            } else {
                health.failed(check.bankCode(), now);
                limit.failed(check.bankCode(), CallLimit.Kind.CHECK);
            }
        });
    }

    private void report(Check check, Answer answer, Instant askedAt, Instant now) {
        outbox.add(
                Topics.BANK_FACTS,
                new BankFact(
                        check.attemptId(),
                        check.bankCode(),
                        check.bankReference(),
                        answer.kind(),
                        BankFact.Source.STATUS_CHECK,
                        "check-" + check.number(),
                        askedAt,
                        null,
                        now,
                        answer.detail()),
                now);
    }
}

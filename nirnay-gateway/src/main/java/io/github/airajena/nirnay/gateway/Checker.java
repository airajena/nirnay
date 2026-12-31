package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.gateway.BankClient.Answer;
import io.github.airajena.nirnay.gateway.CheckTaskStore.Check;
import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Outbox;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.messaging.Topics;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Asks banks what became of an attempt. */
@Component
class Checker {

    private final CheckTaskStore checks;
    private final BankClient banks;
    private final Outbox outbox;
    private final Clock clock;

    Checker(CheckTaskStore checks, BankClient banks, Outbox outbox, Clock clock) {
        this.checks = checks;
        this.banks = banks;
        this.outbox = outbox;
        this.clock = clock;
    }

    Optional<Check> claim(String bankCode) {
        return checks.claim(bankCode, Times.now(clock));
    }

    void ask(Check check) {
        // Before the call: the bank can look at its records at any moment after this.
        Instant askedAt = Times.now(clock);
        Answer answer = banks.find(check.bankCode(), check.bankReference());
        Instant now = Times.now(clock);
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

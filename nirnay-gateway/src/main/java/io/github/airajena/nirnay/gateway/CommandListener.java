package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Message.SendPayment;
import io.github.airajena.nirnay.messaging.Message.StopChecks;
import io.github.airajena.nirnay.messaging.MessageCodec;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.messaging.Topics;
import java.time.Clock;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Takes commands from the payouts service. Every message can come more than once, and in any order. */
@Component
class CommandListener {

    private final MessageCodec codec;
    private final SendTaskStore tasks;
    private final CheckTaskStore checks;
    private final Clock clock;

    CommandListener(MessageCodec codec, SendTaskStore tasks, CheckTaskStore checks, Clock clock) {
        this.codec = codec;
        this.tasks = tasks;
        this.checks = checks;
        this.clock = clock;
    }

    @KafkaListener(topics = Topics.BANK_COMMANDS)
    void onMessage(String text) {
        switch (codec.decode(text)) {
            // Also for a bank we do not know. Then nobody claims it, and it expires, which is a clean end.
            case SendPayment command -> tasks.add(command);
            case StopChecks command -> checks.stop(command.attemptId(), Times.now(clock));
            case BankFact _ -> throw new IllegalArgumentException("a fact has no place in " + Topics.BANK_COMMANDS);
        }
    }
}

package io.github.airajena.nirnay.gateway;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import io.github.airajena.nirnay.messaging.Message;
import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Message.BankFact.Kind;
import io.github.airajena.nirnay.messaging.Message.BankFact.Source;
import io.github.airajena.nirnay.messaging.Message.StopChecks;
import io.github.airajena.nirnay.messaging.Topics;
import io.github.airajena.nirnay.messaging.testing.TopicReader;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;

/** From a command to the facts, through Kafka and HTTP. */
class SendingTest extends GatewayTest {

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private JdbcClient asService;

    @Test
    void sendsOnceHoweverOftenTheCommandComes() {
        try (TopicReader facts = new TopicReader(Topics.BANK_FACTS)) {
            for (int i = 0; i < 3; i++) {
                send(commandFor("BANK_A"));
            }

            await().until(() -> !facts.with(attempt.toString()).isEmpty());
        }
        send(commandFor("BANK_A"));
        // This one was sent after the repeat, so when it is done, the repeat was read.
        UUID later = UUID.randomUUID();
        send(command("BANK_A", later, reference + "-later", Instant.now().plusSeconds(60)));
        await().until(() -> stateOf(later).equals("ANSWERED"));

        assertThat(BANK.calls("POST", reference)).hasSize(2);
        assertThat(stateOf(attempt)).isEqualTo("ANSWERED");
        BankFact fact = factsAbout(attempt).getFirst();
        assertThat(fact.kind()).isEqualTo(Kind.SUCCESS);
        assertThat(fact.source()).isEqualTo(Source.REPLY);
        assertThat(fact.sourceKey()).isEqualTo("reply");
        assertThat(fact.bankReference()).isEqualTo(reference);
    }

    /** FR-21: too late is a proof. */
    @ParameterizedTest
    @ValueSource(strings = {"BANK_A", "BANK_NOBODY_KNOWS"})
    void neverSendsAfterTheExpiry(String bank) {
        send(command(bank, attempt, reference, Instant.now().minusMillis(1)));

        await().until(() -> !factsAbout(attempt).isEmpty());

        assertThat(factsAbout(attempt)).extracting(BankFact::kind).containsExactly(Kind.NOT_SENT);
        assertThat(stateOf(attempt)).isEqualTo("EXPIRED");
        assertThat(BANK.calls("POST", reference)).isEmpty();
    }

    /** B1: silence, then questions until there is an answer or none are left. */
    @Test
    void asksThreeTimesAndNotMore() {
        BANK.onReference(reference, FakeBank.sends(500, ""));

        send(commandFor("BANK_B"));

        await().until(() -> factsAbout(attempt).size() == 4);
        assertThat(factsAbout(attempt))
                .extracting(BankFact::sourceKey)
                .containsExactly("reply", "check-1", "check-2", "check-3");
        assertThat(factsAbout(attempt)).extracting(BankFact::kind).containsOnly(Kind.TIMEOUT);
        await().during(Duration.ofMillis(600))
                .until(() -> BANK.calls("GET", reference).size() == 3);
        // Counted from sending, so that a fast answer of the bank cannot be missed.
        Instant sentAt = BANK.calls("POST", reference).getFirst().at();
        assertThat(BANK.calls("GET", reference).getFirst().at()).isAfter(sentAt.plus(FIRST_CHECK.minusMillis(100)));
    }

    /** The time of the question decides what "not found" proves, so it must not be later than the question. */
    @Test
    void saysWhenItAsked() {
        BANK.onReference(reference, (exchange, name) -> {
            if (exchange.getRequestMethod().equals("GET")) {
                sleep(Duration.ofMillis(300));
                FakeBank.says(404, "NOT_FOUND").answer(exchange, name);
            } else {
                FakeBank.sends(500, "").answer(exchange, name);
            }
        });

        send(commandFor("BANK_B"));

        await().until(() -> factsAbout(attempt).size() == 2);
        BankFact fact = factsAbout(attempt).getLast();
        assertThat(fact.kind()).isEqualTo(Kind.NOT_FOUND);
        assertThat(fact.askedAt())
                .isBefore(BANK.calls("GET", reference).getFirst().at());
        assertThat(fact.observedAt()).isAfter(requireNonNull(fact.askedAt()).plusMillis(300));
    }

    @Test
    void stopsAskingWhenItIsTold() {
        BANK.onReference(reference, FakeBank.sends(500, ""));
        send(commandFor("BANK_B"));
        await().until(() -> BANK.calls("GET", reference).size() == 1);

        send(new StopChecks(attempt));

        await().during(Duration.ofSeconds(1))
                .atMost(Duration.ofSeconds(3))
                .until(() -> BANK.calls("GET", reference).size() == 1);
    }

    /** Kafka promises no order between the two, and we do not need one. */
    @Test
    void remembersAStopThatCameTooEarly() {
        BANK.onReference(reference, FakeBank.sends(500, ""));
        send(new StopChecks(attempt));
        send(commandFor("BANK_B"));

        await().until(() -> BANK.calls("POST", reference).size() == 1);

        await().during(Duration.ofSeconds(1))
                .atMost(Duration.ofSeconds(3))
                .until(() -> BANK.calls("GET", reference).isEmpty());
    }

    /** NFR-6 and B11: a hanging bank fills its own lanes, and the others do not notice. */
    @Test
    void aHangingBankSlowsNobodyElse() {
        BANK.onReference(reference + "-slow", BANK.hangs());
        for (int i = 0; i < 4 * CALLS_PER_BANK; i++) {
            send(command(
                    "BANK_C",
                    UUID.randomUUID(),
                    reference + "-slow-" + i,
                    Instant.now().plusSeconds(60)));
        }
        await().until(() -> BANK.calls("POST", reference + "-slow").size() >= CALLS_PER_BANK);

        List<UUID> healthy =
                IntStream.range(0, 50).mapToObj(_ -> UUID.randomUUID()).toList();
        long start = System.nanoTime();
        healthy.forEach(id -> send(
                command("BANK_D", id, reference + "-fast-" + id, Instant.now().plusSeconds(60))));
        await().until(() -> healthy.stream().allMatch(id -> stateOf(id).equals("ANSWERED")));

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        assertThat(BANK.calls("POST", reference + "-slow")).hasSizeLessThan(4 * CALLS_PER_BANK);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE send_task SET amount_paise = 1",
                "UPDATE send_task SET beneficiary_token = 'me'",
                "UPDATE send_task SET send_before = now() + INTERVAL '1 day'",
                "DELETE FROM send_task",
                "DELETE FROM check_task"
            })
    void theServiceMayNot(String statement) {
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> asService.sql(statement).update())
                .withStackTraceContaining("permission denied");
    }

    private Message.SendPayment commandFor(String bank) {
        return command(bank, attempt, reference, Instant.now().plusSeconds(60));
    }

    private void send(Message message) {
        kafka.send(Topics.BANK_COMMANDS, message.key(), encode(message)).join();
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

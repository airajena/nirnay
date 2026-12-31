package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.messaging.Message.SendPayment;
import io.github.airajena.nirnay.messaging.MessageCodec;
import io.github.airajena.nirnay.messaging.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.GenericContainer;

/** What travels through Kafka, and what happens when something on the way breaks (docs/07 §4). */
class MessagesTest extends ServiceTest {

    private static final Topic COMMANDS = new Topic(KAFKA.getBootstrapServers(), Topics.BANK_COMMANDS);
    private static final Topic DEAD = new Topic(KAFKA.getBootstrapServers(), Topics.dead(Topics.BANK_FACTS));

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private MessageCodec codec;

    @AfterAll
    static void closeTopics() {
        COMMANDS.close();
        DEAD.close();
    }

    @Test
    void aNewPayoutSendsOneCommand() {
        StoredPayout payout = newPayout();
        UUID attempt = attemptsOf(payout.id()).getFirst();

        await().until(() -> !COMMANDS.with(attempt.toString()).isEmpty());

        assertThat(COMMANDS.with(attempt.toString())).hasSize(1);
        SendPayment command =
                (SendPayment) codec.decode(COMMANDS.with(attempt.toString()).getFirst());
        assertThat(command.payoutId()).isEqualTo(payout.id());
        assertThat(command.amountPaise()).isEqualTo(AMOUNT.paise());
        assertThat(command.bankCode()).isEqualTo(BANK);
        assertThat(command.bankReference()).isEqualTo("nir-" + payout.id() + "-1");
        assertThat(command.sendBefore()).isEqualTo(payout.createdAt().plusSeconds(60));
        assertThat(command.refundDeadline()).isEqualTo(payout.refundDeadline());
    }

    /** I3: Kafka may deliver twice. */
    @Test
    void aFactChangesThePayoutOnceHoweverOftenItComes() {
        StoredPayout payout = newPayout();
        UUID attempt = attemptsOf(payout.id()).getFirst();

        for (int i = 0; i < 3; i++) {
            sendFact(attempt, "SUCCESS", "CALLBACK", "c-1", "");
        }

        awaitStatus(payout, Status.PAID);
        await().until(() -> !stopChecksFor(attempt).isEmpty());
        // Whatever comes after the repeats proves that the repeats were read.
        StoredPayout later = newPayout();
        sendFact(attemptsOf(later.id()).getFirst(), "SUCCESS", "CALLBACK", "c-1", "");
        awaitStatus(later, Status.PAID);
        assertThat(ledger(payout.id(), Account.BANK)).isEqualTo(AMOUNT.negated());
        assertThat(count("SELECT count(*) FROM fact WHERE attempt_id = ?", attempt))
                .isEqualTo(1);
        assertThat(stopChecksFor(attempt)).hasSize(1);
    }

    /** I4: nobody waits behind a message that cannot be read. */
    @Test
    void brokenMessagesGoToTheDeadTopicWithAReason() {
        StoredPayout payout = newPayout();
        UUID attempt = attemptsOf(payout.id()).getFirst();
        String marker = UUID.randomUUID().toString();
        String unknownAttempt = UUID.randomUUID().toString();
        String key = attempt.toString();

        send(key, "broken " + marker);
        send(key, envelope("StopChecks", "{\"attemptId\": \"" + marker + "\"}"));
        sendFact(UUID.fromString(unknownAttempt), "SUCCESS", "CALLBACK", "c-1", "");
        sendFact(attempt, "SUCCESS", "CALLBACK", "c-1", "");

        awaitStatus(payout, Status.PAID);
        await().until(() -> DEAD.with(marker).size() == 2);
        await().until(() -> DEAD.with(unknownAttempt).size() == 1);
        assertThat(DEAD.reasonFor("broken " + marker)).contains("not a valid message");
        assertThat(DEAD.reasonFor(unknownAttempt)).contains("unknown attempt");
    }

    /** FR-24: a reference that nobody knows is kept, and never matched by a guess. */
    @Test
    void messagesWithoutAKnownReferenceAreKept() {
        String sourceKey = UUID.randomUUID().toString();
        String body = """
                {"bankCode": "%s", "bankReference": "strange", "kind": "SUCCESS", "source": "CALLBACK",
                 "sourceKey": "%s", "observedAt": "2027-01-10T10:00:00Z"}
                """.formatted(BANK, sourceKey);

        send(sourceKey, envelope("BankFact", body));
        send(sourceKey, envelope("BankFact", body));

        await().until(() -> count("SELECT count(*) FROM unmatched_message WHERE source_key = ?", sourceKey) == 1);
    }

    /** FR-23: this bank honours expiry, so asking after the expiry and the margin proves something, and before not. */
    @Test
    void notFoundIsAProofOnlyIfAskedLateEnough() {
        StoredPayout payout = newPayout();
        UUID attempt = attemptsOf(payout.id()).getFirst();
        Instant trustedAfter = payout.createdAt().plusSeconds(120);

        sendFact(attempt, "NOT_FOUND", "STATUS_CHECK", "check-1", "\"askedAt\": \"" + trustedAfter + "\",");
        sendFact(
                attempt,
                "NOT_FOUND",
                "STATUS_CHECK",
                "check-2",
                "\"askedAt\": \"" + trustedAfter.plusMillis(1) + "\",");

        await().until(() -> attemptsOf(payout.id()).size() == 2);
        assertThat(owner.sql("SELECT kind FROM fact WHERE attempt_id = ? ORDER BY id")
                        .param(attempt)
                        .query(String.class)
                        .list())
                .containsExactly("NOT_FOUND", "NOT_FOUND_FINAL");
    }

    /** I1: Kafka is not needed to accept a payout. */
    @Test
    void payoutsAreAcceptedWhileKafkaIsGone() {
        pause(KAFKA);
        StoredPayout payout;
        try {
            payout = newPayout();
        } finally {
            unpause(KAFKA);
        }
        String attempt = attemptsOf(payout.id()).getFirst().toString();

        await().atMost(Duration.ofSeconds(30))
                .until(() -> !COMMANDS.with(attempt).isEmpty());
    }

    /** S5: a fact that arrives while the database is away is not thrown away. */
    @Test
    void factsWaitWhileTheDatabaseIsGone() throws InterruptedException {
        StoredPayout payout = newPayout();
        UUID attempt = attemptsOf(payout.id()).getFirst();
        pause(POSTGRES);
        try {
            sendFact(attempt, "SUCCESS", "CALLBACK", "c-1", "");
            // Long enough for the first tries to fail.
            Thread.sleep(Duration.ofSeconds(4));
        } finally {
            unpause(POSTGRES);
        }

        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () -> assertThat(payouts.find(payout.id()).orElseThrow().status())
                                .isEqualTo(Status.PAID));
    }

    private StoredPayout newPayout() {
        return accepted(newClient(AMOUNT).order("k1", AMOUNT));
    }

    private void awaitStatus(StoredPayout payout, Status status) {
        await().until(() -> payouts.find(payout.id()).orElseThrow().status() == status);
    }

    private static List<String> stopChecksFor(UUID attempt) {
        return COMMANDS.with(attempt.toString()).stream()
                .filter(text -> text.contains("StopChecks"))
                .toList();
    }

    private void sendFact(UUID attempt, String kind, String source, String sourceKey, String extra) {
        String body = """
                {"attemptId": "%s", "bankCode": "%s", "bankReference": "r", "kind": "%s", "source": "%s", %s
                 "sourceKey": "%s", "observedAt": "%s"}
                """.formatted(attempt, BANK, kind, source, extra, sourceKey, Instant.now());
        send(attempt.toString(), envelope("BankFact", body));
    }

    private void send(String key, String text) {
        kafka.send(Topics.BANK_FACTS, key, text).join();
    }

    private static String envelope(String type, String body) {
        return "{\"id\": \"%s\", \"type\": \"%s\", \"version\": 1, \"occurredAt\": \"2027-01-10T10:00:00Z\", \"body\": %s}"
                .formatted(UUID.randomUUID(), type, body);
    }

    private static long count(String sql, Object param) {
        return owner.sql(sql).param(param).query(Long.class).single();
    }

    private static void pause(GenericContainer<?> container) {
        container
                .getDockerClient()
                .pauseContainerCmd(container.getContainerId())
                .exec();
    }

    private static void unpause(GenericContainer<?> container) {
        container
                .getDockerClient()
                .unpauseContainerCmd(container.getContainerId())
                .exec();
    }
}

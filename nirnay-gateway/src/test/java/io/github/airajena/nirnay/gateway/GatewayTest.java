package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.Message;
import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Message.SendPayment;
import io.github.airajena.nirnay.messaging.MessageCodec;
import io.github.airajena.nirnay.messaging.testing.Infrastructure;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The whole gateway on a real PostgreSQL and a real Kafka, with a bank that follows orders. */
@SpringBootTest(classes = GatewayApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
abstract class GatewayTest {

    static final String PAYMENT_KEY = "payment-key-for-tests-0123456789abcdef";
    static final String SECRET = "callback-secret-for-tests-0123456789abc";
    static final Duration FIRST_CHECK = Duration.ofMillis(400);
    static final int CALLS_PER_BANK = 16;

    /** Lives as long as the JVM, because the service is shared by all tests. */
    static final FakeBank BANK = new FakeBank();

    static final JdbcClient owner = Infrastructure.OWNER;

    @Autowired
    MessageCodec codec;

    /** New for every test, so that tests cannot see each other's payments. */
    final String reference = "nir-" + UUID.randomUUID();

    final UUID attempt = UUID.randomUUID();

    @DynamicPropertySource
    static void connect(DynamicPropertyRegistry settings) {
        Infrastructure.connect(settings);
        settings.add("nirnay.gateway.bank-url", BANK::url);
        settings.add("nirnay.gateway.payment-key", () -> PAYMENT_KEY);
        settings.add("nirnay.gateway.call-timeout", () -> "1s");
        settings.add("nirnay.gateway.calls-per-bank", () -> CALLS_PER_BANK);
        settings.add("nirnay.gateway.checks-after", () -> "400ms, 700ms, 900ms");
        settings.add("nirnay.gateway.checks-per-second", () -> 1_000);
        // Many tests let calls fail, and they share the banks.
        settings.add("nirnay.gateway.failures-until-down", () -> 1_000_000);
        settings.add("nirnay.gateway.expire-every", () -> "100ms");
        for (String bank : List.of("A", "B", "C", "D")) {
            settings.add("nirnay.gateway.callback-secrets.BANK_" + bank, () -> SECRET);
        }
    }

    SendPayment command(String bankCode, UUID attemptId, String bankReference, Instant sendBefore) {
        return new SendPayment(
                UUID.randomUUID(),
                attemptId,
                1,
                bankCode,
                bankReference,
                400_000,
                "ben_1",
                sendBefore,
                sendBefore.plus(Duration.ofHours(30)));
    }

    String encode(Message message) {
        return codec.encode(UUID.randomUUID(), message, Instant.now());
    }

    /** What the gateway wants to tell the payouts service about this attempt, in the order of writing. */
    List<BankFact> factsAbout(UUID attemptId) {
        return owner
                .sql("SELECT body::TEXT FROM outbox WHERE message_key = :key ORDER BY id")
                .param("key", attemptId.toString())
                .query(String.class)
                .list()
                .stream()
                .map(text -> (BankFact) codec.decode(text))
                .toList();
    }

    static String stateOf(UUID attemptId) {
        return owner.sql("SELECT state FROM send_task WHERE attempt_id = ?")
                .param(attemptId)
                .query(String.class)
                .optional()
                .orElse("none");
    }
}

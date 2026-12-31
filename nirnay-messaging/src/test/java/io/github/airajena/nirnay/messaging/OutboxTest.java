package io.github.airajena.nirnay.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import io.github.airajena.nirnay.messaging.Message.StopChecks;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The outbox with crashes planted at every step. */
class OutboxTest {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");
    private static final Clock CLOCK = Clock.systemUTC();

    static {
        POSTGRES.start();
    }

    private final DriverManagerDataSource database =
            new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    private final JdbcClient jdbc = JdbcClient.create(database);
    private final TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(database));
    private final Outbox outbox = new Outbox(jdbc, new MessageCodec());
    private final List<String> arrived = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void createTable() {
        jdbc.sql("DROP TABLE IF EXISTS outbox").update();
        jdbc.sql("""
                CREATE TABLE outbox (id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, topic TEXT NOT NULL,
                    message_key TEXT NOT NULL, body JSONB NOT NULL, created_at TIMESTAMPTZ NOT NULL,
                    published_at TIMESTAMPTZ)
                """).update();
    }

    @Test
    void aRolledBackChangeSendsNothing() {
        transaction.executeWithoutResult(status -> {
            add(1);
            status.setRollbackOnly();
        });

        publisher(this::deliver).publishAll();

        assertThat(arrived).isEmpty();
    }

    @Test
    void publishesEverythingOnce() {
        add(450);

        publisher(this::deliver).publishAll();
        publisher(this::deliver).publishAll();

        assertThat(arrived).hasSize(450).doesNotHaveDuplicates();
        assertThat(outbox.delay(Instant.now())).isZero();
    }

    /** We die before Kafka has the messages. */
    @Test
    void aCrashBeforeSendingLosesNothing() {
        add(3);

        assertThatIllegalStateException()
                .isThrownBy(() -> publisher((_, _, _) -> {
                            throw new IllegalStateException("planted crash");
                        })
                        .publishBatch());
        assertThat(outbox.delay(Instant.now())).isPositive();
        publisher(this::deliver).publishAll();

        assertThat(arrived).hasSize(3).doesNotHaveDuplicates();
    }

    /** Kafka has the messages, and we die before we write that down. They come twice, with the same ID. */
    @Test
    void aCrashAfterSendingRepeatsTheSameMessages() {
        add(3);
        List<String> last = new ArrayList<>();

        assertThatIllegalStateException()
                .isThrownBy(() -> publisher((topic, key, body) -> {
                            last.add(key);
                            var delivered = deliver(topic, key, body);
                            if (last.size() == 3) {
                                throw new IllegalStateException("planted crash");
                            }
                            return delivered;
                        })
                        .publishBatch());
        publisher(this::deliver).publishAll();

        assertThat(arrived).hasSize(6);
        assertThat(arrived.subList(3, 6)).containsExactlyElementsOf(arrived.subList(0, 3));
    }

    @Test
    void twoCopiesShareTheWork() throws InterruptedException {
        add(2_000);

        try (var copies = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                copies.execute(() -> publisher(this::deliver).publishAll());
            }
        }

        assertThat(arrived).hasSize(2_000).doesNotHaveDuplicates();
    }

    @Test
    void oldMessagesAreDeletedOnlyIfPublished() {
        Instant weekAgo = Instant.now().minus(Duration.ofDays(8));
        outbox.add("topic", new StopChecks(UUID.randomUUID()), weekAgo);
        outbox.add("topic", new StopChecks(UUID.randomUUID()), weekAgo);
        jdbc.sql("UPDATE outbox SET published_at = created_at WHERE id = (SELECT min(id) FROM outbox)")
                .update();

        assertThat(outbox.deletePublishedBefore(Instant.now().minus(Duration.ofDays(7))))
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single())
                .isEqualTo(1);
    }

    private void add(int messages) {
        for (int i = 0; i < messages; i++) {
            outbox.add("topic", new StopChecks(UUID.randomUUID()), Instant.now());
        }
    }

    private CompletableFuture<?> deliver(String topic, String key, String body) {
        arrived.add(body);
        return CompletableFuture.completedFuture(null);
    }

    private OutboxPublisher publisher(OutboxPublisher.Sender sender) {
        return new OutboxPublisher(outbox, sender, transaction, CLOCK);
    }
}

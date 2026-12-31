package io.github.airajena.nirnay.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.gateway.CheckTaskStore.Check;
import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Message.BankFact.Kind;
import io.github.airajena.nirnay.messaging.Outbox;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * FR-20: however many copies run, and wherever they die, one attempt means at most one call. The bank of these tests is
 * not in the settings, so the running service leaves its tasks alone.
 */
class AtMostOnceTest extends GatewayTest {

    /** Not an exception that anybody handles, just like a killed process. */
    private static final class Killed extends Error {
        private static final long serialVersionUID = 1L;
    }

    private static final Instant EXPIRY = Instant.now().plusSeconds(600).truncatedTo(ChronoUnit.MICROS);

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private SendTaskStore tasks;

    @Autowired
    private CheckTaskStore checks;

    @Autowired
    private BankHealth health;

    @Autowired
    private CallLimit limit;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Outbox outbox;

    @Autowired
    private GatewaySettings settings;

    private final String bank = "BANK_" + UUID.randomUUID();
    private final Map<String, Integer> calls = new ConcurrentHashMap<>();

    /** S1, S2 and S4: eight copies that die before, during and after the call. */
    @Test
    void oneAttemptIsOneCallHoweverManyCopiesDie() {
        List<UUID> attempts = addTasks(400);

        try (var threads = Executors.newFixedThreadPool(8)) {
            for (int copy = 0; copy < 8; copy++) {
                threads.execute(() -> {
                    boolean more = true;
                    while (more) {
                        more = sendOneAndPerhapsDie();
                    }
                });
            }
        }

        assertThat(calls.values()).containsOnly(1);
        assertThat(calls).hasSizeBetween(200, 399);
        List<String> states = attempts.stream().map(GatewayTest::stateOf).toList();
        assertThat(states).contains("ANSWERED", "SENDING").doesNotContain("READY");
        // Whoever died left a trace: these attempts will be asked about.
        assertThat(owner.sql("SELECT count(*) FROM check_task WHERE bank_code = ?")
                        .param(bank)
                        .query(Long.class)
                        .single())
                .isEqualTo(400);
        // Without an answer there is no fact, and nobody pretends that nothing was sent.
        attempts.stream()
                .filter(id -> stateOf(id).equals("SENDING"))
                .forEach(id -> assertThat(factsAbout(id)).isEmpty());
    }

    private boolean sendOneAndPerhapsDie() {
        Sender sender = sender(Clock.systemUTC());
        try {
            Optional<SendTask> task = sender.claim(bank);
            task.ifPresent(sender::send);
            return task.isPresent();
        } catch (Killed e) {
            return true;
        }
    }

    /** S3: we claimed in time, and then were too slow to call. Then the call must not happen any more. */
    @Test
    void aClaimedTaskIsNotSentAfterItsExpiry() {
        UUID slow = addTasks(1).getFirst();
        SendTask task = sender(Clock.systemUTC()).claim(bank).orElseThrow();

        sender(Clock.fixed(EXPIRY, ZoneOffset.UTC)).send(task);

        assertThat(calls).isEmpty();
        assertThat(stateOf(slow)).isEqualTo("EXPIRED");
        assertThat(factsAbout(slow)).extracting(BankFact::kind).containsExactly(Kind.NOT_SENT);
    }

    /** FR-25 and G5: a check counts when it is taken, so dying never leads to a fourth one. */
    @Test
    void neverMoreThanThreeChecksHoweverManyCopiesAsk() {
        addTasks(100).forEach(_ -> sender(Clock.systemUTC()).claim(bank));
        Map<Check, Integer> taken = new ConcurrentHashMap<>();

        for (int round = 1; round <= 5; round++) {
            Instant now = Instant.now().plus(Duration.ofHours(round));
            try (var threads = Executors.newFixedThreadPool(8)) {
                for (int copy = 0; copy < 8; copy++) {
                    threads.execute(() -> {
                        for (var check = checks.claim(bank, now); check.isPresent(); check = checks.claim(bank, now)) {
                            taken.merge(check.get(), 1, Integer::sum);
                        }
                    });
                }
            }
        }

        assertThat(taken).hasSize(300);
        assertThat(taken.values()).containsOnly(1);
        assertThat(new HashSet<>(taken.keySet().stream().map(Check::number).toList()))
                .containsExactlyInAnyOrder(1, 2, 3);
    }

    /** The same with real questions, and copies that die before, during and after them. */
    @Test
    void aCheckCountsEvenIfWeDieWhileAsking() {
        addTasks(50).forEach(_ -> sender(Clock.systemUTC()).claim(bank));

        askForDays(checks, _ -> {});

        assertThat(calls.values()).allMatch(asked -> asked <= 3).contains(3);
    }

    /** The planted mistake "count a status check after making it" (docs/08 §5). Then a crash allows a fourth one. */
    @Test
    void countingAfterwardsAsksTooOften() {
        addTasks(50).forEach(_ -> sender(Clock.systemUTC()).claim(bank));
        CheckTaskStore careless = new CheckTaskStore(jdbc, settings) {
            @Override
            Optional<Check> claim(String bankCode, Instant now) {
                Optional<Check> check = super.claim(bankCode, now);
                check.ifPresent(claimed -> jdbc.sql(
                                "UPDATE check_task SET used = used - 1, next_at = now() WHERE attempt_id = ?")
                        .param(claimed.attemptId())
                        .update());
                return check;
            }
        };

        askForDays(
                careless,
                reference -> jdbc.sql("""
                        UPDATE check_task SET used = least(3, used + 1) WHERE attempt_id = :attempt
                        """)
                        .param("attempt", UUID.fromString(reference.substring(4)))
                        .update());

        assertThat(calls.values()).anyMatch(asked -> asked > 3);
    }

    private void askForDays(CheckTaskStore store, Consumer<String> afterAnswer) {
        BankClient client = new BankClient(settings, new SimpleMeterRegistry()) {
            @Override
            Answer find(String bankCode, String reference) {
                dieSometimes();
                calls.merge(reference, 1, Integer::sum);
                dieSometimes();
                afterAnswer.accept(reference);
                return Answer.of(Kind.PENDING);
            }
        };
        for (int hour = 1; hour <= 8; hour++) {
            Checker checker = new Checker(
                    transaction,
                    store,
                    client,
                    health,
                    limit,
                    settings,
                    outbox,
                    Clock.fixed(Instant.now().plus(Duration.ofHours(hour)), ZoneOffset.UTC));
            for (int i = 0; i < 50; i++) {
                try {
                    checker.claim(bank).ifPresent(checker::ask);
                } catch (Killed e) {
                    // The next copy goes on.
                }
            }
        }
    }

    /** After an outage of hours, the three questions must not follow each other within one second. */
    @Test
    void keepsTheDistanceBetweenChecksAfterALongPause() {
        addTasks(1);
        sender(Clock.systemUTC()).claim(bank);
        Instant late = Instant.now().plus(Duration.ofHours(5));

        assertThat(checks.claim(bank, late)).isPresent();
        assertThat(checks.claim(bank, late)).isEmpty();
        assertThat(checks.claim(bank, late.plusMillis(299))).isEmpty();
        assertThat(checks.claim(bank, late.plusMillis(300))).isPresent();
    }

    /** Most checks left first, then the closest deadline (design §12). */
    @Test
    void asksFirstWhereMostChecksAreLeft() {
        List<UUID> ids = addTasks(3);
        ids.forEach(_ -> sender(Clock.systemUTC()).claim(bank));
        Instant now = Instant.now().plus(Duration.ofHours(1));
        owner.sql("UPDATE check_task SET used = 1 WHERE attempt_id = ?")
                .param(ids.get(0))
                .update();
        owner.sql("UPDATE check_task SET deadline = deadline - INTERVAL '1 h' WHERE attempt_id = ?")
                .param(ids.get(2))
                .update();

        assertThat(IntStream.range(0, 3)
                        .mapToObj(_ -> checks.claim(bank, now).orElseThrow().attemptId()))
                .containsExactly(ids.get(2), ids.get(1), ids.get(0));
    }

    private List<UUID> addTasks(int count) {
        List<UUID> attempts =
                IntStream.range(0, count).mapToObj(_ -> UUID.randomUUID()).toList();
        attempts.forEach(id -> tasks.add(command(bank, id, "nir-" + id, EXPIRY)));
        return attempts;
    }

    private Sender sender(Clock clock) {
        BankClient client = new BankClient(settings, new SimpleMeterRegistry()) {
            @Override
            Answer pay(SendTask task) {
                dieSometimes();
                calls.merge(task.bankReference(), 1, Integer::sum);
                dieSometimes();
                return Answer.of(Kind.SUCCESS);
            }
        };
        return new Sender(transaction, tasks, checks, client, health, limit, outbox, clock);
    }

    private static void dieSometimes() {
        if (ThreadLocalRandom.current().nextInt(10) == 0) {
            throw new Killed();
        }
    }
}

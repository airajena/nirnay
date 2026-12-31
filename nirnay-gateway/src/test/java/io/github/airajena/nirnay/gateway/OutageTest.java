package io.github.airajena.nirnay.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Message.BankFact.Kind;
import io.github.airajena.nirnay.messaging.Outbox;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** B12, with two complete copies of the gateway and a bank of their own. */
class OutageTest extends GatewayTest {

    private static final Duration PROBE_EVERY = Duration.ofMillis(800);

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SendTaskStore tasks;

    @Autowired
    private Outbox outbox;

    private final String bank = "BANK_" + UUID.randomUUID();
    private final FakeBank server = new FakeBank();
    private List<Lanes> copies = List.of();

    @AfterEach
    void stop() {
        server.close();
        copies.forEach(Lanes::stop);
    }

    @Test
    void aBankThatIsDownIsLeftAloneUntilItAnswersAgain() {
        server.onReference("nir", FakeBank.sends(503, ""));
        startCopies(server.url());
        List<UUID> early = addTasks(100, Duration.ofSeconds(60));

        await(() -> isDown());
        sleep(Duration.ofSeconds(1));
        int callsUntilQuiet = server.calls("", "").size();
        List<UUID> late = addTasks(20, Duration.ofSeconds(1));
        await(() -> late.stream().allMatch(id -> stateOf(id).equals("EXPIRED")));

        // Whatever was not sent is proven not sent. Only open calls and probes still reached the bank.
        assertThat(late).allSatisfy(id -> assertThat(kindsOf(id)).containsExactly(Kind.NOT_SENT));
        assertThat(callsUntilQuiet).isLessThan(60);
        int calls = server.calls("", "").size();
        sleep(PROBE_EVERY.multipliedBy(3));
        assertThat(server.calls("", "").size() - calls).isBetween(1, 5);

        server.onReference("nir", FakeBank.says("PAID"));
        await(() -> early.stream().allMatch(id -> kindsOf(id).contains(Kind.SUCCESS)));
        // What waited did not go out all at once. The first second allows a quarter of 40.
        assertThat(owner.sql("SELECT used FROM call_window WHERE bank_code = ? AND kind = 'SEND' AND used > 0"
                                + " ORDER BY second_start LIMIT 1")
                        .param(bank)
                        .query(Integer.class)
                        .single())
                .isLessThanOrEqualTo(10);
        assertThat(isDown()).isFalse();
    }

    /** Nobody listens, so nothing arrives. That is proof, and no check is used up by it. */
    @Test
    void aBankWithoutAConnectionProvablyGotNothing() {
        GatewaySettings settings = settings(server.url());
        Sender sender = sender(settings);
        UUID sent = addTasks(1, Duration.ofSeconds(60)).getFirst();
        server.onReference("nir", FakeBank.says("PENDING"));
        sender.send(sender.claim(bank).orElseThrow());
        server.close();

        UUID refused = addTasks(1, Duration.ofSeconds(60)).getFirst();
        sender.send(sender.claim(bank).orElseThrow());
        Checker checker = checker(settings, Clock.offset(Clock.systemUTC(), Duration.ofSeconds(2)));
        // The attempt with the closest deadline comes first, and that is the one that was sent.
        CheckTaskStore.Check check = checker.claim(bank).orElseThrow();
        assertThat(check.attemptId()).isEqualTo(sent);
        assertThat(usedChecksOf(sent)).isEqualTo(1);
        checker.ask(check);

        assertThat(stateOf(refused)).isEqualTo("EXPIRED");
        assertThat(kindsOf(refused)).containsExactly(Kind.NOT_SENT);
        assertThat(usedChecksOf(sent)).isZero();
        assertThat(kindsOf(sent)).containsExactly(Kind.PENDING);
    }

    private static int usedChecksOf(UUID attemptId) {
        return owner.sql("SELECT used FROM check_task WHERE attempt_id = ?")
                .param(attemptId)
                .query(Integer.class)
                .single();
    }

    private boolean isDown() {
        return health(settings(server.url())).stateOf(bank, Instant.now()) == BankHealth.State.DOWN;
    }

    private void startCopies(URI url) {
        copies = IntStream.range(0, 2).mapToObj(_ -> copy(settings(url))).toList();
        copies.forEach(Lanes::start);
    }

    private Lanes copy(GatewaySettings settings) {
        return new Lanes(settings, sender(settings), checker(settings, Clock.systemUTC()));
    }

    private Sender sender(GatewaySettings settings) {
        CheckTaskStore checks = new CheckTaskStore(jdbc, settings);
        return new Sender(
                transaction,
                tasks,
                checks,
                new BankClient(settings, new SimpleMeterRegistry()),
                health(settings),
                new CallLimit(jdbc, settings),
                outbox,
                Clock.systemUTC());
    }

    private Checker checker(GatewaySettings settings, Clock clock) {
        return new Checker(
                transaction,
                new CheckTaskStore(jdbc, settings),
                new BankClient(settings, new SimpleMeterRegistry()),
                health(settings),
                new CallLimit(jdbc, settings),
                settings,
                outbox,
                clock);
    }

    private BankHealth health(GatewaySettings settings) {
        return new BankHealth(jdbc, settings);
    }

    private GatewaySettings settings(URI url) {
        return new GatewaySettings(
                url,
                PAYMENT_KEY,
                Duration.ofSeconds(1),
                Duration.ofMinutes(5),
                4,
                List.of(Duration.ofMillis(500), Duration.ofSeconds(4), Duration.ofSeconds(8)),
                40,
                5,
                PROBE_EVERY,
                Duration.ofMinutes(10),
                Map.of(bank, SECRET));
    }

    private List<UUID> addTasks(int count, Duration validFor) {
        Instant sendBefore = Instant.now().plus(validFor);
        List<UUID> ids =
                IntStream.range(0, count).mapToObj(_ -> UUID.randomUUID()).toList();
        ids.forEach(id -> tasks.add(command(bank, id, "nir-" + id, sendBefore)));
        return ids;
    }

    private List<Kind> kindsOf(UUID attemptId) {
        return factsAbout(attemptId).stream().map(BankFact::kind).toList();
    }

    private static void await(Callable<Boolean> condition) {
        Awaitility.await().atMost(Duration.ofSeconds(30)).until(condition);
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}

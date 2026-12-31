package io.github.airajena.nirnay.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.Consumer;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** NFR-3: whatever we kill, the books end up equal to the record of the bank. */
@Tag("system")
class RandomKillsTest {

    private static final Duration PATIENCE = Duration.ofSeconds(90);
    /** How many business days of the banks a run ends by hand. Each bank has one file for each. */
    private static final int CLOSED_DAYS = 4;

    private static final ZoneId BANK_ZONE = ZoneId.of("Asia/Kolkata");

    static LongStream seeds() {
        long first = Long.getLong("nirnay.seed", 1);
        return LongStream.range(first, first + Integer.getInteger("nirnay.runs", 1));
    }

    @ParameterizedTest(name = "seed {0}")
    @MethodSource("seeds")
    void theBooksEqualTheRecordOfTheBank(long seed) throws InterruptedException {
        assertThat(run(seed, _ -> {})).as("broken guarantees").isEmpty();
    }

    /** A test that never fails proves nothing (docs/08 §5). */
    @Test
    void sendingAgainAfterACrashIsNoticed() throws InterruptedException {
        List<String> violations = run(
                Long.getLong("nirnay.seed", 1),
                system -> system.gatewayDatabase.sql("""
                                UPDATE send_task
                                   SET state = 'READY', claimed_at = NULL, send_before = now() + INTERVAL '10 s'
                                 WHERE state = 'SENDING'
                                """).update());

        assertThat(violations).anyMatch(violation -> violation.startsWith("FR-20"));
    }

    /**
     * One run from the first order to the last closed case.
     *
     * @param mistake happens after every kill
     * @return the broken guarantees
     */
    private static List<String> run(long seed, Consumer<RunningSystem> mistake) throws InterruptedException {
        waitUntilTheDayIsLongEnough();
        long start = System.nanoTime();
        SplittableRandom random = new SplittableRandom(seed);
        Path logs = Path.of(System.getProperty("nirnay.logs"), "seed-" + seed);
        try (RunningSystem system = new RunningSystem(seed, logs)) {
            system.start();
            Customers customers = new Customers(random.split());
            customers.register(system.payoutsDatabase);
            Chaos chaos = new Chaos(system, random.split(), () -> mistake.accept(system));
            List<Customers.Answer> answers;
            try (chaos) {
                answers = customers.orderEverything(system.api);
                closeDay(system);
                Thread.sleep(Duration.ofMillis(random.nextLong(4_000)));
                closeDay(system);
                waitUntilNothingCanBeSent(system.payoutsDatabase);
                // The day of the last payments, and the next one with their returns.
                closeDay(system);
                closeDay(system);
                Thread.sleep(Duration.ofMillis(random.nextLong(3_000)));
            }
            Operator operator = new Operator(system.api, random.split());
            closeEverything(system, operator);

            List<String> violations = new ArrayList<>(new Checker(system.payoutsDatabase, system.bank)
                    .check(customers, answers, operator.writtenOffPaise()));
            operator.puzzles().forEach(puzzle -> violations.add("G7 broken: nobody can settle " + puzzle));
            assertThat(secretsIn(logs)).as("secrets in a log").isEmpty();
            System.out.printf(
                    "seed %d: %d s, %d kills, %d times trouble in the network, %d cases closed, payouts %s%n",
                    seed,
                    Duration.ofNanos(System.nanoTime() - start).toSeconds(),
                    chaos.kills(),
                    chaos.disturbances(),
                    operator.closed(),
                    statuses(system.payoutsDatabase));
            return violations;
        }
    }

    private static List<String> secretsIn(Path logs) {
        try (Stream<Path> files = Files.list(logs)) {
            return files.flatMap(file -> {
                        String text = read(file);
                        return RunningSystem.secrets().stream()
                                .filter(text::contains)
                                .map(secret -> secret + " in " + file);
                    })
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void closeDay(RunningSystem system) {
        system.bank.sure("POST", "/control/close-day", "");
    }

    /** At midnight in India our calendar would overtake the days that this test ends by hand. */
    private static void waitUntilTheDayIsLongEnough() throws InterruptedException {
        while (LocalTime.now(BANK_ZONE).isAfter(LocalTime.of(23, 55))) {
            Thread.sleep(Duration.ofSeconds(5));
        }
    }

    /** After this, no new attempt is allowed, and every request has arrived or never will. */
    private static void waitUntilNothingCanBeSent(JdbcClient database) {
        OffsetDateTime lastOrder = database.sql("SELECT max(created_at) FROM payout")
                .query(OffsetDateTime.class)
                .single();
        waitUntil(lastOrder
                .toInstant()
                .plus(RunningSystem.REFUND_DEADLINE)
                .minus(RunningSystem.LAST_ATTEMPT_BEFORE_DEADLINE));
        OffsetDateTime lastSending = database.sql("SELECT max(send_before) FROM attempt")
                .query(OffsetDateTime.class)
                .single();
        waitUntil(lastSending.toInstant().plus(RunningSystem.LONGEST_TRAVEL).plusMillis(500));
    }

    private static void waitUntil(Instant time) {
        await().atMost(PATIENCE).until(() -> Instant.now().isAfter(time));
    }

    /** Until files have told us about every attempt, and people have closed every case. */
    private static void closeEverything(RunningSystem system, Operator operator) {
        JdbcClient database = system.payoutsDatabase;
        await().atMost(PATIENCE).until(() -> system.services().stream().allMatch(Copy::isHealthy));
        String open = """
                SELECT (SELECT ? * count(DISTINCT bank_code) FROM attempt) - (SELECT count(*) FROM bank_file)
                     + (SELECT count(*) FROM attempt WHERE file_proof_at IS NULL)
                     + (SELECT count(*) FROM bank_file_row WHERE applied_at IS NULL)
                     + (SELECT count(*) FROM outbox WHERE published_at IS NULL)
                     + (SELECT count(*) FROM payout WHERE status IN ('PROCESSING', 'IN_REVIEW'))
                """;
        // All files, because the last one may hold nothing but the return of a payment that we know already.
        await("every file is applied, and every attempt is in a file, or in none")
                .atMost(PATIENCE)
                .until(() ->
                        database.sql(open).param(CLOSED_DAYS).query(Long.class).single() == 0);
        await("every case that can be closed is closed").atMost(PATIENCE).until(() -> {
            operator.workOnCases();
            return database.sql("SELECT count(*) FROM review_case WHERE closed_at IS NULL")
                            .query(Long.class)
                            .single()
                    == operator.puzzles().size();
        });
    }

    private static List<String> statuses(JdbcClient database) {
        return database.sql("SELECT status || ' ' || count(*) FROM payout GROUP BY status ORDER BY status")
                .query(String.class)
                .list();
    }
}

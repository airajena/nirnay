package io.github.airajena.nirnay.payouts.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.payouts.FactKind;
import io.github.airajena.nirnay.payouts.ReviewService;
import io.github.airajena.nirnay.payouts.ServiceTest;
import io.github.airajena.nirnay.payouts.StoredFact;
import io.github.airajena.nirnay.payouts.StoredPayout;
import io.github.airajena.nirnay.payouts.files.BankFileStore.FileId;
import io.github.airajena.nirnay.payouts.files.BankFileStore.RowKey;
import io.github.airajena.nirnay.payouts.files.FileLoader.Outcome;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** What the files of a bank do to payouts, and that a file can never be half believed (docs/07 §2). */
class BankFilesTest extends ServiceTest {

    /** What the bank offers: path of a file to its text. */
    private static final Map<String, String> OFFERED = new ConcurrentHashMap<>();

    /** Files whose download gets stuck until the test lets go. */
    private static final Map<String, CountDownLatch> HANGING = new ConcurrentHashMap<>();

    private static final HttpServer BANK_SERVER = startServer();

    @TempDir
    private Path folder;

    @Autowired
    private FileLoader loader;

    @Autowired
    private FileApplier applier;

    @Autowired
    private FileFetcher fetcher;

    @Autowired
    private BankFileStore store;

    @Autowired
    private ReviewService reviews;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JdbcTemplate batches;

    /** Every test has a bank of its own, so files of one test mean nothing to another. */
    private final String bank = "BANK_" + UUID.randomUUID();

    private Client client;

    @DynamicPropertySource
    static void bankServer(DynamicPropertyRegistry settings) {
        settings.add(
                "nirnay.files.bank-url",
                () -> "http://127.0.0.1:" + BANK_SERVER.getAddress().getPort());
    }

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/", exchange -> {
                CountDownLatch hangs = HANGING.get(exchange.getRequestURI().getPath());
                if (hangs != null) {
                    waitFor(hangs);
                }
                boolean known = ("Bearer " + FILE_KEY)
                        .equals(exchange.getRequestHeaders().getFirst("Authorization"));
                String text = OFFERED.get(exchange.getRequestURI().getPath());
                byte[] body = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(
                        known ? (text == null ? 404 : 200) : 401, body.length == 0 ? -1 : body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @BeforeEach
    void addClient() {
        client = newClient(Money.ofPaise(1_000_000_000));
        addBank(bank);
    }

    @Test
    void aRowConfirmsAPayment() throws Exception {
        StoredPayout payout = newPayout("k1");
        facts.learn(StoredFact.message(
                attempt(payout), FactKind.SUCCESS, StoredFact.Source.CALLBACK, "c-1", Instant.now()));
        assertThat(now(payout).provisional()).isTrue();

        load(firstDay(payout), debit(payout, AMOUNT));
        applier.applyRows();

        assertThat(now(payout).status()).isEqualTo(Status.PAID);
        assertThat(now(payout).provisional()).isFalse();
        assertThat(bankAccount()).isEqualTo(AMOUNT.negated());
    }

    /** B7: the row counts, and not what we asked for. The difference is visible. */
    @Test
    void theAmountOfTheRowIsBooked() throws Exception {
        StoredPayout payout = newPayout("k1");
        Money more = AMOUNT.plus(Money.ofPaise(100));

        load(firstDay(payout), debit(payout, more));
        applier.applyRows();

        assertThat(bankAccount()).isEqualTo(more.negated());
        assertThat(ledger(payout.id(), Account.RISK)).isEqualTo(Money.ofPaise(100));
    }

    /** A bank that pays twice breaks its promise. We cannot prevent it, but we see it (G3). */
    @Test
    void aPaymentThatIsListedTwiceIsBookedTwice() throws Exception {
        StoredPayout payout = newPayout("k1");

        load(firstDay(payout), debit(payout, AMOUNT), debit(payout, AMOUNT));
        applier.applyRows();

        assertThat(bankAccount()).isEqualTo(AMOUNT.plus(AMOUNT).negated());
        assertThat(ledger(payout.id(), Account.RISK)).isEqualTo(AMOUNT);
    }

    /** FR-32 and B8: money moved, so our books follow, even if nobody knows why. */
    @Test
    void aRowWeCannotExplainIsBookedAnyway() throws Exception {
        LocalDate day = firstDay(newPayout("k1"));

        load(day, "FEE-1|DEBIT|1500", "GIFT|CREDIT|200");
        applier.applyRows();

        assertThat(bankAccount()).isEqualTo(Money.ofPaise(-1_300));
        assertThat(balance("UNEXPLAINED")).isEqualTo(Money.ofPaise(1_300));
        assertThat(owner.sql("SELECT count(*) FROM review_case WHERE bank_code = ? AND closed_at IS NULL")
                        .param(bank)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    /** FR-31: in no file means not paid, so the next attempt is safe. */
    @Test
    void anAbsentAttemptIsFollowedByTheNextOne() throws Exception {
        StoredPayout payout = newPayout("k1");

        for (LocalDate day = firstDay(payout); !day.isAfter(lastDay(payout)); day = day.plusDays(1)) {
            applier.findAbsent();
            assertThat(attemptsOf(payout.id())).as("before the last file").hasSize(1);
            load(day);
        }
        applier.findAbsent();

        assertThat(attemptsOf(payout.id())).hasSize(2);
        assertThat(kindsOf(payout)).containsExactly("ABSENT");
    }

    @Test
    void aMissingFileProvesNothing() throws Exception {
        StoredPayout payout = newPayout("k1");
        owner.sql("UPDATE attempt SET listed_until = listed_from + 2 WHERE payout_id = ?")
                .param(payout.id())
                .update();
        LocalDate day = firstDay(payout);

        load(day);
        load(day.plusDays(2));
        applier.findAbsent();
        assertThat(kindsOf(payout)).isEmpty();

        load(day.plusDays(1));
        applier.findAbsent();
        assertThat(kindsOf(payout)).containsExactly("ABSENT");
    }

    /** The row is there, but nobody has applied it yet. That is not absence. */
    @Test
    void aLoadedRowCountsBeforeItIsApplied() throws Exception {
        StoredPayout payout = newPayout("k1");
        loadAllDays(payout, debit(payout, AMOUNT));

        applier.findAbsent();

        assertThat(kindsOf(payout)).isEmpty();
    }

    @Test
    void anotherBanksFileSaysNothingAboutOurs() throws Exception {
        StoredPayout payout = newPayout("k1");
        String other = "BANK_" + UUID.randomUUID();
        addBank(other);

        loader.load(new FileId(other, firstDay(payout)), write(other, firstDay(payout)));
        loader.load(
                new FileId(other, firstDay(payout).plusDays(1)),
                write(other, firstDay(payout).plusDays(1)));
        applier.findAbsent();

        assertThat(kindsOf(payout)).isEmpty();
    }

    /** F2 */
    @Test
    void aBrokenFileChangesNothing() {
        StoredPayout payout = newPayout("k1");
        LocalDate day = firstDay(payout);

        assertThatExceptionOfType(BadFileException.class).isThrownBy(() -> {
            Path file = write(bank, day, debit(payout, AMOUNT));
            String text = Files.readString(file);
            Files.writeString(file, text.substring(0, text.indexOf("T|")));
            loader.load(new FileId(bank, day), file);
        });

        assertThat(storedRows()).isZero();
        assertThat(store.hashOf(new FileId(bank, day))).isEmpty();
    }

    /** F3 and F4 */
    @Test
    void theFirstFileOfADayStays() throws Exception {
        StoredPayout payout = newPayout("k1");
        LocalDate day = firstDay(payout);

        assertThat(load(day, debit(payout, AMOUNT))).isEqualTo(Outcome.LOADED);
        assertThat(load(day, debit(payout, AMOUNT))).isEqualTo(Outcome.SAME_AGAIN);
        assertThat(load(day)).isEqualTo(Outcome.DIFFERENT);
        applier.applyRows();
        applier.applyRows();

        assertThat(bankAccount()).isEqualTo(AMOUNT.negated());
        assertThat(storedRows()).isEqualTo(1);
    }

    /** F5: we die in the middle of 2,500 rows. */
    @Test
    void aCrashWhileLoadingLeavesNothingBehind() throws Exception {
        LocalDate day = firstDay(newPayout("k1"));
        String[] rows = new String[2_500];
        Arrays.setAll(rows, i -> "FEE-" + i + "|DEBIT|1");
        BankFileStore dying = new BankFileStore(jdbc, batches) {
            private int calls;

            @Override
            void insertRows(FileId file, List<BankFileReader.Row> some) {
                super.insertRows(file, some);
                if (++calls == 2) {
                    throw new IllegalStateException("planted crash");
                }
            }
        };
        FileLoader crashing = new FileLoader(transaction, dying, Clock.systemUTC());

        assertThatIllegalStateException()
                .isThrownBy(() -> crashing.load(new FileId(bank, day), write(bank, day, rows)));
        assertThat(storedRows()).isZero();
        assertThat(load(day, rows)).isEqualTo(Outcome.LOADED);
        assertThat(storedRows()).isEqualTo(2_500);
    }

    /** F6: we die after every single step, and start again. */
    @Test
    void aCrashWhileApplyingRepeatsNothing() throws Exception {
        StoredPayout payout = newPayout("k1");
        load(firstDay(payout), debit(payout, AMOUNT), "FEE-1|DEBIT|1500", debit(payout, AMOUNT));

        for (int alive = 0; alive < 4; alive++) {
            int[] left = {alive};
            BankFileStore dying = new BankFileStore(jdbc, batches) {
                @Override
                void markApplied(RowKey row, Instant now) {
                    super.markApplied(row, now);
                    if (left[0]-- == 0) {
                        throw new DataAccessResourceFailureException("planted crash");
                    }
                }
            };
            try {
                new FileApplier(transaction, dying, facts, reviews, Clock.systemUTC()).applyRows();
            } catch (DataAccessResourceFailureException e) {
                // Died.
            }
        }
        applier.applyRows();

        assertThat(bankAccount()).isEqualTo(Money.ofPaise(-801_500));
        assertThat(balance("UNEXPLAINED")).isEqualTo(Money.ofPaise(1_500));
    }

    /** A mistake of ours in one row must not hide the rows behind it. */
    @Test
    void oneBadRowDoesNotStopTheOthers() throws Exception {
        LocalDate day = firstDay(newPayout("k1"));
        load(day, "A|DEBIT|1", "B|DEBIT|2", "C|DEBIT|4");
        BankFileStore failing = new BankFileStore(jdbc, batches) {
            @Override
            void markApplied(RowKey row, Instant now) {
                if (row.id().rowNumber() == 1) {
                    throw new IllegalStateException("planted mistake");
                }
                super.markApplied(row, now);
            }
        };

        new FileApplier(transaction, failing, facts, reviews, Clock.systemUTC()).applyRows();
        assertThat(bankAccount()).isEqualTo(Money.ofPaise(-6));

        applier.applyRows();
        assertThat(bankAccount()).isEqualTo(Money.ofPaise(-7));
    }

    /** The race of docs/08 §6: a file loads while others apply rows and look for absent attempts. */
    @RepeatedTest(10)
    void loadingApplyingAndSearchingAtOnceFindsNoFalseAbsence() throws Exception {
        List<StoredPayout> listed = new ArrayList<>();
        List<StoredPayout> absent = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            StoredPayout payout = newPayout("k" + i);
            if (i % 2 == 0) {
                listed.add(payout);
                rows.add(debit(payout, AMOUNT));
            } else {
                absent.add(payout);
            }
        }
        LocalDate first = firstDay(listed.getFirst());
        Path firstFile = write(bank, first, rows.toArray(String[]::new));
        Path secondFile = write(bank, first.plusDays(1));

        CyclicBarrier start = new CyclicBarrier(6);
        List<Throwable> problems = Collections.synchronizedList(new ArrayList<>());
        try (var threads = Executors.newFixedThreadPool(6)) {
            for (Step step : List.<Step>of(
                    () -> loader.load(new FileId(bank, first), firstFile),
                    () -> loader.load(new FileId(bank, first.plusDays(1)), secondFile),
                    () -> loader.load(new FileId(bank, first), firstFile),
                    applier::findAbsent,
                    applier::findAbsent,
                    applier::applyRows)) {
                threads.execute(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < 5; i++) {
                            step.run();
                        }
                    } catch (Exception e) {
                        problems.add(e);
                    }
                });
            }
        }
        applier.applyRows();
        applier.findAbsent();

        assertThat(problems).isEmpty();
        assertThat(listed).allSatisfy(payout -> assertThat(kindsOf(payout)).containsExactly("SETTLED"));
        assertThat(absent).allSatisfy(payout -> assertThat(kindsOf(payout)).containsExactly("ABSENT"));
        assertThat(bankAccount()).isEqualTo(Money.ofPaise(-5 * AMOUNT.paise()));
    }

    private interface Step {
        void run() throws Exception;
    }

    /** F1: a late file is no problem, however late. */
    @Test
    void fetchesEveryPastDayThatIsMissing() throws Exception {
        StoredPayout payout = newPayout("k1");
        LocalDate today = firstDay(payout);
        owner.sql(
                        "UPDATE attempt SET listed_from = listed_from - 3, listed_until = listed_from - 1 WHERE payout_id = ?")
                .param(payout.id())
                .update();
        offer(today.minusDays(3), debit(payout, AMOUNT));
        offer(today.minusDays(1));
        // Never asked for, because today is not over.
        offer(today, "FEE|DEBIT|1");

        fetchAll();
        assertThat(loadedDays()).containsExactly(today.minusDays(3), today.minusDays(1));

        offer(today.minusDays(2));
        fetchAll();
        applier.applyRows();
        assertThat(loadedDays()).containsExactly(today.minusDays(3), today.minusDays(2), today.minusDays(1));
        assertThat(now(payout).status()).isEqualTo(Status.PAID);
    }

    @Test
    void takesTheCompleteFileAfterABrokenOne() throws Exception {
        StoredPayout payout = newPayout("k1");
        LocalDate yesterday = firstDay(payout).minusDays(1);
        owner.sql("UPDATE attempt SET listed_from = listed_from - 1 WHERE payout_id = ?")
                .param(payout.id())
                .update();
        String whole = Files.readString(write(bank, yesterday, debit(payout, AMOUNT)));
        OFFERED.put("/" + bank + "/files/" + yesterday, whole.substring(0, whole.length() - 3));

        fetchAll();
        assertThat(loadedDays()).isEmpty();
        OFFERED.put("/" + bank + "/files/" + yesterday, whole);
        fetchAll();

        assertThat(loadedDays()).containsExactly(yesterday);
    }

    @Test
    void looksAgainWhetherAFileWasReplaced() throws Exception {
        StoredPayout payout = newPayout("k1");
        LocalDate yesterday = firstDay(payout).minusDays(1);
        owner.sql("UPDATE attempt SET listed_from = listed_from - 1 WHERE payout_id = ?")
                .param(payout.id())
                .update();
        load(yesterday);
        FileId file = new FileId(bank, yesterday);
        Instant loadedAt = Instant.now();

        assertThat(store.toFetch(yesterday, loadedAt.minusSeconds(60), loadedAt.minusSeconds(3600)))
                .doesNotContain(file);
        assertThat(store.toFetch(yesterday, loadedAt.plusSeconds(60), loadedAt.minusSeconds(3600)))
                .contains(file);
        assertThat(store.toFetch(yesterday, loadedAt.plusSeconds(60), loadedAt.plusSeconds(60)))
                .doesNotContain(file);
    }

    /** Found by the game day: files were fetched one after the other. */
    @Test
    void aBankThatHangsDoesNotDelayTheFilesOfOthers() throws Exception {
        String hanging = "HANGING_" + UUID.randomUUID();
        addBank(hanging);
        for (String one : List.of(bank, hanging)) {
            StoredPayout payout = accepted(client.order("k-" + one, AMOUNT, one));
            owner.sql("UPDATE attempt SET listed_from = listed_from - 1 WHERE payout_id = ?")
                    .param(payout.id())
                    .update();
        }
        LocalDate yesterday = LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(1);
        offer(yesterday);
        CountDownLatch hangs = new CountDownLatch(1);
        HANGING.put("/" + hanging + "/files/" + yesterday, hangs);

        List<Future<?>> firstRound = fetcher.startFetching();
        await().until(() -> loadedDays().equals(List.of(yesterday)));

        // The next round leaves the busy bank alone.
        for (Future<?> bankIsDone : fetcher.startFetching()) {
            bankIsDone.get(10, TimeUnit.SECONDS);
        }
        assertThat(firstRound).anyMatch(round -> !round.isDone());

        hangs.countDown();
        for (Future<?> round : firstRound) {
            round.get();
        }
    }

    private void fetchAll() throws Exception {
        for (Future<?> bankIsDone : fetcher.startFetching()) {
            bankIsDone.get();
        }
    }

    private StoredPayout newPayout(String key) {
        return accepted(client.order(key, AMOUNT, bank));
    }

    private StoredPayout now(StoredPayout payout) {
        return payouts.find(payout.id()).orElseThrow();
    }

    private static UUID attempt(StoredPayout payout) {
        return attemptsOf(payout.id()).getFirst();
    }

    private static LocalDate firstDay(StoredPayout payout) {
        return day("listed_from", payout);
    }

    private static LocalDate lastDay(StoredPayout payout) {
        return day("listed_until", payout);
    }

    private static LocalDate day(String column, StoredPayout payout) {
        return owner.sql("SELECT " + column + " FROM attempt WHERE payout_id = ? AND number = 1")
                .param(payout.id())
                .query(LocalDate.class)
                .single();
    }

    private static String debit(StoredPayout payout, Money amount) {
        return "nir-" + payout.id() + "-1|DEBIT|" + amount.paise();
    }

    /** The first file has the rows, the others are empty. */
    private void loadAllDays(StoredPayout payout, String... rows) throws Exception {
        load(firstDay(payout), rows);
        for (LocalDate day = firstDay(payout).plusDays(1); !day.isAfter(lastDay(payout)); day = day.plusDays(1)) {
            load(day);
        }
    }

    private Outcome load(LocalDate day, String... rows) throws Exception {
        return loader.load(new FileId(bank, day), write(bank, day, rows));
    }

    private void offer(LocalDate day, String... rows) throws IOException {
        OFFERED.put("/" + bank + "/files/" + day, Files.readString(write(bank, day, rows)));
    }

    /** @param rows reference, direction and amount */
    private Path write(String bankCode, LocalDate day, String... rows) throws IOException {
        StringBuilder text = new StringBuilder("H|1|" + bankCode + "|" + day + "\n");
        long debits = 0;
        long credits = 0;
        for (int i = 0; i < rows.length; i++) {
            text.append("R|" + (i + 1) + "|" + rows[i] + "|" + day + "T10:00:03+05:30\n");
            long paise = Long.parseLong(rows[i].substring(rows[i].lastIndexOf('|') + 1));
            if (rows[i].contains("|DEBIT|")) {
                debits += paise;
            } else {
                credits += paise;
            }
        }
        text.append("T|" + rows.length + "|" + debits + "|" + credits + "\n");
        return Files.writeString(Files.createTempFile(folder, "file", ".txt"), text);
    }

    private long storedRows() {
        return owner.sql("SELECT count(*) FROM bank_file_row WHERE bank_code = ?")
                .param(bank)
                .query(Long.class)
                .single();
    }

    private List<LocalDate> loadedDays() {
        return owner.sql("SELECT file_date FROM bank_file WHERE bank_code = ? ORDER BY file_date")
                .param(bank)
                .query(LocalDate.class)
                .list();
    }

    private static List<String> kindsOf(StoredPayout payout) {
        return owner.sql("""
                SELECT f.kind FROM fact f JOIN attempt a ON a.id = f.attempt_id
                 WHERE a.payout_id = ? AND a.number = 1 ORDER BY f.id
                """).param(payout.id()).query(String.class).list();
    }

    private Money bankAccount() {
        return balance("BANK");
    }

    private Money balance(String account) {
        return Money.ofPaise(
                owner.sql("SELECT coalesce(sum(delta_paise), 0) FROM ledger_entry WHERE bank_code = ? AND account = ?")
                        .param(bank)
                        .param(account)
                        .query(Long.class)
                        .single());
    }
}

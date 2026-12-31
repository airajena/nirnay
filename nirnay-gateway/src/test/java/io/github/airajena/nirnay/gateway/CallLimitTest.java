package io.github.airajena.nirnay.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.gateway.CallLimit.Kind;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** FR-27: all copies together stay below one limit, and the limit follows the bank. */
class CallLimitTest extends GatewayTest {

    private record Window(int allowed, int used, int failed) {}

    @Autowired
    private JdbcClient jdbc;

    private final String bank = "BANK_" + UUID.randomUUID();

    @Test
    void manyCopiesNeverPassTheLimitTogether() {
        AtomicInteger permits = askFor(Duration.ofSeconds(4), 8, false);

        List<Window> windows = windows();
        assertThat(windows).allMatch(window -> window.used() <= window.allowed());
        assertThat(windows.stream().mapToInt(Window::used).sum()).isEqualTo(permits.get());
        // Starts low and grows by one in each second.
        assertThat(windows).extracting(Window::allowed).startsWith(10, 11, 12, 13);
        // Seconds in the middle are used up completely.
        assertThat(windows.subList(1, windows.size() - 1)).allMatch(window -> window.used() == window.allowed());
    }

    @Test
    void aBankInTroubleGetsFewerQuestions() {
        askFor(Duration.ofSeconds(3), 2, true);

        assertThat(windows()).extracting(Window::allowed).startsWith(10, 5, 2);
    }

    @Test
    void theHighestValueIsNeverPassed() {
        CallLimit limit = limit();
        owner.sql(
                        "INSERT INTO call_window VALUES (?, 'CHECK', date_trunc('second', now()) - INTERVAL '1 s', 40, 40, 4)")
                .param(bank)
                .update();

        limit.takePermit(bank, Kind.CHECK);

        // Four of forty are not more than one in ten.
        assertThat(windows()).extracting(Window::allowed).startsWith(40, 40);
    }

    /** Without room for more, a limit that nobody uses up must not grow, or cutting it in half would mean nothing. */
    @Test
    void onlyAFullSecondLetsTheLimitGrow() {
        owner.sql("INSERT INTO call_window VALUES (?, 'SEND', date_trunc('second', now()) - INTERVAL '1 s', 40, 39, 0)")
                .param(bank)
                .update();

        limit().takePermit(bank, Kind.SEND);

        assertThat(windows()).extracting(Window::allowed).startsWith(40, 40);
    }

    @Test
    void paymentsReturnFasterThanChecks() {
        owner.sql("INSERT INTO call_window VALUES (?, 'SEND', date_trunc('second', now()) - INTERVAL '1 s', 40, 40, 0)")
                .param(bank)
                .update();

        limit().takePermit(bank, Kind.SEND);

        assertThat(windows()).extracting(Window::allowed).startsWith(40, 51);
    }

    private AtomicInteger askFor(Duration time, int copies, boolean everyCheckFails) {
        AtomicInteger permits = new AtomicInteger();
        long end = System.nanoTime() + time.toNanos();
        try (var threads = Executors.newFixedThreadPool(copies)) {
            for (int copy = 0; copy < copies; copy++) {
                threads.execute(() -> {
                    CallLimit limit = limit();
                    while (System.nanoTime() < end) {
                        if (limit.takePermit(bank, Kind.CHECK)) {
                            permits.incrementAndGet();
                            if (everyCheckFails) {
                                limit.failed(bank, Kind.CHECK);
                            }
                        }
                    }
                });
            }
        }
        return permits;
    }

    private CallLimit limit() {
        return new CallLimit(jdbc, BankHealthTest.outageSettings(bank, 40));
    }

    private List<Window> windows() {
        return owner.sql("SELECT allowed, used, failed FROM call_window WHERE bank_code = ? ORDER BY second_start")
                .param(bank)
                .query((row, _) -> new Window(row.getInt(1), row.getInt(2), row.getInt(3)))
                .list();
    }
}

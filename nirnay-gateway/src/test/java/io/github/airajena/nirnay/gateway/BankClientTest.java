package io.github.airajena.nirnay.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.gateway.BankClient.Answer;
import io.github.airajena.nirnay.messaging.Message.BankFact.Kind;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Only a complete and valid answer about our reference may prove anything (docs/05 §2, B13). */
class BankClientTest {

    private static final String REFERENCE = "nir-1";
    private static final Duration TIMEOUT = Duration.ofMillis(300);

    private final FakeBank bank = new FakeBank();
    private final BankClient client = new BankClient(settings(bank.url()), new SimpleMeterRegistry());

    @AfterEach
    void close() {
        bank.close();
    }

    @ParameterizedTest
    @CsvSource({
        "200, PAID, SUCCESS",
        "200, DECLINED, DECLINED",
        "200, REFUSED, REFUSED",
        "200, PENDING, PENDING",
        "404, NOT_FOUND, NOT_FOUND",
        // Words that do not fit to the code, and words we do not know.
        "200, NOT_FOUND, TIMEOUT",
        "404, PAID, TIMEOUT",
        "200, paid, TIMEOUT",
        "200, SETTLED_MAYBE, TIMEOUT",
        "202, PAID, TIMEOUT",
        "400, DECLINED, TIMEOUT",
        "500, PAID, TIMEOUT"
    })
    void understandsOnlyWhatIsAgreed(int code, String status, Kind expected) {
        bank.onReference(REFERENCE, FakeBank.says(code, status));

        assertThat(client.pay(task()).kind()).isEqualTo(expected);
        assertThat(client.find("BANK_A", REFERENCE).kind()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = ';',
            value = {
                "200; ''",
                "200; null",
                "200; {}",
                "200; {\"reference\":\"nir-1\",\"stat",
                "200; {\"status\":\"PAID\"}",
                "200; {\"reference\":\"nir-2\",\"status\":\"PAID\"}",
                // A proxy or a wrong address answers like this. It must never look like "not found".
                "404; ''",
                "404; <html>Not Found</html>",
                "404; {\"status\":404,\"error\":\"Not Found\"}"
            })
    void nothingFollowsFromABrokenAnswer(int code, String body) {
        bank.onReference(REFERENCE, FakeBank.sends(code, body));

        Answer answer = client.find("BANK_A", REFERENCE);

        assertThat(answer.kind()).isEqualTo(Kind.TIMEOUT);
        assertThat(answer.detail()).startsWith("HTTP " + code);
    }

    @Test
    void aHugeAnswerIsNotReadToTheEnd() {
        bank.onReference(REFERENCE, FakeBank.sends(200, " ".repeat(100_000)));

        assertThat(client.find("BANK_A", REFERENCE).kind()).isEqualTo(Kind.TIMEOUT);
    }

    @Test
    void givesUpOnSilence() {
        bank.onReference("hangs", bank.hangs());
        bank.onReference("stops", bank.stopsInTheMiddle());

        for (String reference : List.of("hangs", "stops")) {
            long start = System.nanoTime();
            Answer answer = client.find("BANK_A", reference);
            assertThat(answer.detail()).isEqualTo("no answer in 300 ms");
            assertThat(answer.reached()).isTrue();
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(TIMEOUT.multipliedBy(5));
        }
    }

    /** Many HTTP clients repeat a call that got no answer. A repeated payment pays twice, and a repeated check is uncounted. */
    @Test
    void neverRepeatsACallOnItsOwn() {
        bank.onReference("fine", FakeBank.says("PAID"));
        bank.onReference(REFERENCE, FakeBank.hangsUp());

        for (boolean reusedConnection : List.of(false, true)) {
            if (reusedConnection) {
                client.find("BANK_A", "fine");
            }
            int before = bank.calls("", REFERENCE).size();

            assertThat(client.find("BANK_A", REFERENCE).isUsable()).isFalse();
            assertThat(client.pay(task()).reached()).isTrue();

            assertThat(bank.calls("", REFERENCE)).hasSize(before + 2);
        }
    }

    @Test
    void aClosedPortMeansThatNothingWasSent() {
        URI nobody = bank.url();
        bank.close();

        Answer answer = new BankClient(settings(nobody), new SimpleMeterRegistry()).pay(task());

        assertThat(answer.isUsable()).isFalse();
        assertThat(answer.reached()).isFalse();
    }

    @Test
    void sendsTheRequestAsAgreed() {
        client.pay(task());

        FakeBank.Call call = bank.calls("POST", REFERENCE).getFirst();
        assertThat(call.bank()).isEqualTo("BANK_A");
        assertThat(call.key()).isEqualTo("Bearer " + GatewayTest.PAYMENT_KEY);
        assertThat(call.body()).isEqualTo("""
                {"reference":"nir-1","amountPaise":400000,"beneficiary":"ben_1","validUntil":"2027-01-10T10:01:00Z"}""");
    }

    static SendTask task() {
        return new SendTask(
                UUID.randomUUID(), "BANK_A", REFERENCE, 400_000, "ben_1", Instant.parse("2027-01-10T10:01:00Z"));
    }

    private static GatewaySettings settings(URI bankUrl) {
        return new GatewaySettings(
                bankUrl,
                GatewayTest.PAYMENT_KEY,
                TIMEOUT,
                Duration.ofMinutes(5),
                1,
                List.of(),
                1,
                1,
                Duration.ofSeconds(1),
                Duration.ofMinutes(10),
                Map.of("BANK_A", GatewayTest.SECRET));
    }
}

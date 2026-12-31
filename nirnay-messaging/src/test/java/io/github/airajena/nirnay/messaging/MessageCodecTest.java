package io.github.airajena.nirnay.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Message.SendPayment;
import io.github.airajena.nirnay.messaging.Message.StopChecks;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class MessageCodecTest {

    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00.123456Z");
    private static final UUID ID = UUID.fromString("0198f3a2-0000-7000-8000-000000000001");

    private final MessageCodec codec = new MessageCodec();

    static Stream<Message> messages() {
        return Stream.of(
                new SendPayment(ID, ID, 1, "BANK_C", 3, "nir-1", 400_000, "ben_1", NOW, NOW.plusSeconds(60)),
                new StopChecks(ID),
                new BankFact(
                        ID,
                        "BANK_C",
                        "nir-1",
                        BankFact.Kind.NOT_FOUND,
                        BankFact.Source.STATUS_CHECK,
                        "check-1",
                        NOW,
                        null,
                        NOW,
                        null));
    }

    @ParameterizedTest
    @MethodSource("messages")
    void readsWhatItWrote(Message message) {
        assertThat(codec.decode(codec.encode(ID, message, NOW))).isEqualTo(message);
    }

    /** The format is a contract with a service that may run an older or a newer version. */
    @Test
    void theFormatStaysTheSame() {
        assertThat(codec.encode(ID, new StopChecks(ID), NOW)).isEqualTo("""
                {"id":"%s","type":"StopChecks","version":1,"occurredAt":"2027-01-10T10:00:00.123456Z",\
                "body":{"attemptId":"%s"}}""".formatted(ID, ID));
    }

    @Test
    void ignoresFieldsOfNewerVersions() {
        String text = """
                {"type": "StopChecks", "version": 1, "new": 1, "body": {"attemptId": "%s", "alsoNew": true}}
                """.formatted(ID);

        assertThat(codec.decode(text)).isEqualTo(new StopChecks(ID));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "null",
                "nonsense",
                "{}",
                "{\"type\": \"StopChecks\", \"version\": 1}",
                "{\"type\": \"StopChecks\", \"version\": 1, \"body\": {}}",
                "{\"type\": \"StopChecks\", \"version\": 1, \"body\": {\"attemptId\": \"x\"}}",
                "{\"type\": \"StopChecks\", \"version\": 2, \"body\": {}}",
                "{\"type\": \"Unknown\", \"version\": 1, \"body\": {}}",
                "{\"type\": \"BankFact\", \"version\": 1, \"body\": {\"bankCode\": \"B\", \"kind\": \"NOT_FOUND\","
                        + " \"source\": \"REPLY\", \"sourceKey\": \"r\", \"observedAt\": \"2027-01-10T10:00:00Z\"}}"
            })
    void refusesWhatItCannotRead(String text) {
        assertThatExceptionOfType(UnreadableMessageException.class).isThrownBy(() -> codec.decode(text));
    }
}

package io.github.airajena.nirnay.messaging;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Messages as JSON in an envelope with type and version.
 *
 * <p>Unknown fields are ignored, so that the other service can be updated first. An unknown type or version is refused.
 */
public final class MessageCodec {

    private static final int VERSION = 1;

    private static final Map<String, Class<? extends Message>> TYPES = Stream.of(
                    Message.SendPayment.class, Message.StopChecks.class, Message.BankFact.class)
            .collect(Collectors.toUnmodifiableMap(Class::getSimpleName, Function.identity()));

    private record Envelope(
            @Nullable UUID id,
            @Nullable String type,
            int version,
            @Nullable Instant occurredAt,
            @Nullable JsonNode body) {}

    // Not the mapper of the API, which is strict on purpose.
    private final JsonMapper json = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();

    public String encode(UUID id, Message message, Instant occurredAt) {
        String type = message.getClass().getSimpleName();
        return json.writeValueAsString(new Envelope(id, type, VERSION, occurredAt, json.valueToTree(message)));
    }

    /**
     * Reads a message.
     *
     * @throws UnreadableMessageException if it is broken, or of a type or version that we do not know
     */
    public Message decode(String text) {
        try {
            Envelope envelope = json.readValue(text, Envelope.class);
            if (envelope == null || envelope.body() == null || envelope.type() == null) {
                throw new UnreadableMessageException("the envelope is not complete");
            }
            Class<? extends Message> type = TYPES.get(envelope.type());
            if (type == null || envelope.version() != VERSION) {
                throw new UnreadableMessageException(
                        "unknown type " + envelope.type() + " version " + envelope.version());
            }
            return json.treeToValue(envelope.body(), type);
        } catch (JacksonException e) {
            throw new UnreadableMessageException("not a valid message: " + e.getOriginalMessage(), e);
        }
    }
}

package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Outbox;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.messaging.Topics;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Where banks report results on their own. We say yes only after the result is stored, so they can try again. */
@RestController
class CallbackController {

    private record Callback(
            @Nullable String messageId,
            @Nullable String reference,
            @Nullable String status,
            @Nullable Instant bankTime) {}

    private static final Logger LOG = LoggerFactory.getLogger(CallbackController.class);
    private static final int LONGEST_BODY = 16 * 1024;

    private final GatewaySettings settings;
    private final SendTaskStore tasks;
    private final Outbox outbox;
    private final GatewayMetrics metrics;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    CallbackController(
            GatewaySettings settings, SendTaskStore tasks, Outbox outbox, GatewayMetrics metrics, Clock clock) {
        this.metrics = metrics;
        this.settings = settings;
        this.tasks = tasks;
        this.outbox = outbox;
        this.clock = clock;
    }

    @PostMapping("/callbacks/{bankCode}")
    ResponseEntity<Void> onCallback(
            @PathVariable String bankCode,
            @RequestHeader(name = "X-Bank-Signature", required = false) @Nullable String signature,
            InputStream content)
            throws IOException {
        byte[] body = content.readNBytes(LONGEST_BODY + 1);
        if (body.length > LONGEST_BODY) {
            return answer(HttpStatus.CONTENT_TOO_LARGE);
        }
        Instant now = Times.now(clock);
        String secret = settings.callbackSecrets().get(bankCode);
        if (secret == null || !Signature.isValid(signature, body, secret, now, settings.callbackMaxAge())) {
            metrics.forgedCallbacks(bankCode).increment();
            return answer(HttpStatus.UNAUTHORIZED);
        }
        Callback callback;
        try {
            callback = json.readValue(body, Callback.class);
        } catch (JacksonException e) {
            return answer(HttpStatus.BAD_REQUEST);
        }
        if (callback == null
                || callback.messageId() == null
                || callback.reference() == null
                || callback.status() == null) {
            return answer(HttpStatus.BAD_REQUEST);
        }
        BankFact.Kind kind = BankClient.kindOf(callback.status());
        if (kind == BankFact.Kind.NOT_FOUND) {
            // Only an answer to a question can say this, because it counts from when we asked.
            return answer(HttpStatus.BAD_REQUEST);
        }
        UUID attemptId = tasks.findAttempt(bankCode, callback.reference()).orElse(null);
        outbox.add(
                Topics.BANK_FACTS,
                new BankFact(
                        attemptId,
                        bankCode,
                        callback.reference(),
                        kind,
                        BankFact.Source.CALLBACK,
                        callback.messageId(),
                        null,
                        callback.bankTime(),
                        now,
                        null),
                now);
        return answer(HttpStatus.NO_CONTENT);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<Void> onDatabaseTrouble(Exception e) {
        LOG.warn("cannot store a callback, the bank has to try again: {}", e.toString());
        return answer(HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static ResponseEntity<Void> answer(HttpStatus status) {
        return ResponseEntity.status(status).build();
    }
}

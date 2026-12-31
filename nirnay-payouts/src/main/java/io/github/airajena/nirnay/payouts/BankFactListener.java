package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.BankProfile;
import io.github.airajena.nirnay.messaging.Message;
import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.MessageCodec;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.messaging.Topics;
import java.sql.Types;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Takes facts from the gateway. Every message can come more than once. */
@Component
class BankFactListener {

    private final MessageCodec codec;
    private final FactService facts;
    private final PayoutStore payouts;
    private final BankStore banks;
    private final JdbcClient jdbc;

    BankFactListener(MessageCodec codec, FactService facts, PayoutStore payouts, BankStore banks, JdbcClient jdbc) {
        this.codec = codec;
        this.facts = facts;
        this.payouts = payouts;
        this.banks = banks;
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = Topics.BANK_FACTS)
    void onMessage(String text) {
        Message message = codec.decode(text);
        if (!(message instanceof BankFact fact)) {
            throw new IllegalArgumentException("a command has no place in " + Topics.BANK_FACTS);
        }
        UUID attemptId = fact.attemptId();
        if (attemptId == null) {
            keepUnmatched(fact);
            return;
        }
        facts.learn(new StoredFact(
                attemptId,
                kindOf(fact, attemptId),
                null,
                StoredFact.Source.valueOf(fact.source().name()),
                fact.sourceKey(),
                fact.askedAt(),
                fact.bankTime(),
                null,
                fact.observedAt()));
    }

    /**
     * Whether "not found" is a proof is decided once, with the profile that the attempt was created with (ADR-005).
     * Otherwise a new profile next month would change old verdicts.
     */
    private FactKind kindOf(BankFact fact, UUID attemptId) {
        if (fact.kind() != BankFact.Kind.NOT_FOUND) {
            return FactKind.valueOf(fact.kind().name());
        }
        StoredAttempt attempt = payouts.findAttempt(attemptId)
                .orElseThrow(() -> new IllegalArgumentException("unknown attempt " + attemptId));
        BankProfile profile = banks.profile(attempt.bankCode(), attempt.profileVersion());
        return profile.provesNotFound(attempt.sendBefore(), Objects.requireNonNull(fact.askedAt()))
                ? FactKind.NOT_FOUND_FINAL
                : FactKind.NOT_FOUND;
    }

    /** Never matched by amount or time, because that would be a guess (FR-24). */
    private void keepUnmatched(BankFact fact) {
        jdbc.sql("""
                INSERT INTO unmatched_message (bank_code, bank_reference, source_key, kind, received_at)
                VALUES (:bank, :reference, :sourceKey, :kind, :at)
                ON CONFLICT (bank_code, source_key) DO NOTHING
                """)
                .param("bank", fact.bankCode())
                .param("reference", fact.bankReference(), Types.VARCHAR)
                .param("sourceKey", fact.sourceKey())
                .param("kind", fact.kind().name())
                .param("at", Times.toSql(fact.observedAt()))
                .update();
    }
}

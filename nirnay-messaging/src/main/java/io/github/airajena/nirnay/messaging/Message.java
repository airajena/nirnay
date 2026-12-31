package io.github.airajena.nirnay.messaging;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** What the two services tell each other (docs/05 §1). New fields have to be optional. */
public sealed interface Message {

    /** Decides the partition. Nothing depends on the order of messages, so this only spreads the load. */
    String key();

    /** Pay this once, before it expires. */
    record SendPayment(
            UUID payoutId,
            UUID attemptId,
            int attemptNumber,
            String bankCode,
            int profileVersion,
            String bankReference,
            long amountPaise,
            String beneficiaryToken,
            Instant sendBefore,
            Instant refundDeadline)
            implements Message {

        public SendPayment {
            Objects.requireNonNull(payoutId, "payoutId");
            Objects.requireNonNull(attemptId, "attemptId");
            Objects.requireNonNull(bankCode, "bankCode");
            Objects.requireNonNull(bankReference, "bankReference");
            Objects.requireNonNull(beneficiaryToken, "beneficiaryToken");
            Objects.requireNonNull(sendBefore, "sendBefore");
            Objects.requireNonNull(refundDeadline, "refundDeadline");
            if (amountPaise <= 0) {
                throw new IllegalArgumentException("amountPaise has to be positive");
            }
        }

        @Override
        public String key() {
            return attemptId.toString();
        }
    }

    /** The outcome is known, so the bank does not need to be asked any more. */
    record StopChecks(UUID attemptId) implements Message {

        public StopChecks {
            Objects.requireNonNull(attemptId, "attemptId");
        }

        @Override
        public String key() {
            return attemptId.toString();
        }
    }

    /**
     * What we heard from a bank, or proved ourselves.
     *
     * @param attemptId empty if the gateway did not know the reference
     * @param sourceKey the same message twice has the same key
     * @param askedAt when a status check started. Decides whether "not found" is final
     * @param bankTime the time according to the bank
     * @param detail the reason code of the bank
     */
    record BankFact(
            @Nullable UUID attemptId,
            String bankCode,
            @Nullable String bankReference,
            Kind kind,
            Source source,
            String sourceKey,
            @Nullable Instant askedAt,
            @Nullable Instant bankTime,
            Instant observedAt,
            @Nullable String detail)
            implements Message {

        public enum Kind {
            NOT_SENT,
            SUCCESS,
            DECLINED,
            REFUSED,
            NOT_FOUND,
            PENDING,
            TIMEOUT
        }

        public enum Source {
            GATEWAY,
            REPLY,
            CALLBACK,
            STATUS_CHECK
        }

        public BankFact {
            Objects.requireNonNull(bankCode, "bankCode");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(sourceKey, "sourceKey");
            Objects.requireNonNull(observedAt, "observedAt");
            if (kind == Kind.NOT_FOUND) {
                Objects.requireNonNull(askedAt, "askedAt is needed to judge 'not found'");
            }
        }

        @Override
        public String key() {
            return attemptId == null ? sourceKey : attemptId.toString();
        }
    }
}

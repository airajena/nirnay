package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Fact;
import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One row of the table {@code fact}.
 *
 * @param amount only for rows of a file
 * @param sourceKey the same message twice has the same key, so it counts once
 * @param askedAt when a status check started
 * @param recordedBy the person, if a person told us
 */
public record StoredFact(
        UUID attemptId,
        FactKind kind,
        @Nullable Money amount,
        Source source,
        String sourceKey,
        @Nullable Instant askedAt,
        @Nullable Instant bankTime,
        @Nullable String recordedBy,
        Instant receivedAt) {

    public enum Source {
        GATEWAY,
        REPLY,
        CALLBACK,
        STATUS_CHECK,
        FILE,
        PERSON
    }

    /** A message from the gateway. */
    public static StoredFact message(
            UUID attemptId, FactKind kind, Source source, String sourceKey, Instant receivedAt) {
        return new StoredFact(attemptId, kind, null, source, sourceKey, null, null, null, receivedAt);
    }

    /** A row of a bank file. */
    public static StoredFact fileRow(UUID attemptId, FactKind kind, Money amount, RowId row, Instant receivedAt) {
        return new StoredFact(attemptId, kind, amount, Source.FILE, keyOf(row), null, null, null, receivedAt);
    }

    /** What the bank told a person. */
    static StoredFact confirmedNotPaid(UUID attemptId, String sourceKey, String person, Instant receivedAt) {
        return new StoredFact(
                attemptId, FactKind.CONFIRMED_NOT_PAID, null, Source.PERSON, sourceKey, null, null, person, receivedAt);
    }

    /** What the rules get to see. Empty for history. */
    Optional<Fact> proof() {
        return switch (kind) {
            case SETTLED -> Optional.of(new Fact.Settled(rowId(), amountOfRow()));
            case RETURNED -> Optional.of(new Fact.Returned(rowId(), amountOfRow()));
            default -> Optional.ofNullable(kind.signal());
        };
    }

    private Money amountOfRow() {
        return Objects.requireNonNull(amount, "a file row has an amount");
    }

    private static String keyOf(RowId row) {
        return row.fileDate() + "/" + row.rowNumber();
    }

    private RowId rowId() {
        int slash = sourceKey.indexOf('/');
        return new RowId(
                LocalDate.parse(sourceKey.substring(0, slash)), Integer.parseInt(sourceKey.substring(slash + 1)));
    }
}

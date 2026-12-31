package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One row of the table {@code review_case}: something that needs a person.
 *
 * @param reasons names of {@link io.github.airajena.nirnay.core.ReviewReason}, or {@link #UNEXPLAINED_ROW}
 * @param open money that nobody has dealt with yet. Above zero we may lose it, below zero it is not ours. Zero while the
 *     outcome is not known
 * @param closedAt null while the case is open
 */
public record ReviewCase(
        long id,
        Subject subject,
        List<String> reasons,
        Money open,
        Instant openedAt,
        @Nullable Instant closedAt) {

    /** Money moved at the bank, and nobody knows why. */
    static final String UNEXPLAINED_ROW = "UNEXPLAINED_ROW";

    public ReviewCase {
        reasons = List.copyOf(reasons);
    }

    /** What the case is about. */
    public sealed interface Subject {

        String bankCode();

        record OfPayout(UUID payoutId, String bankCode) implements Subject {}

        /** A row of a bank file that belongs to no payout. */
        record OfRow(String bankCode, RowId row, String reference) implements Subject {}
    }
}

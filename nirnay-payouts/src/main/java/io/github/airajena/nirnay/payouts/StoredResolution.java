package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Money;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One row of the table {@code case_resolution}: what a person did about a case.
 *
 * @param amount only for actions that move money
 */
public record StoredResolution(
        long caseId,
        String requestKey,
        RequestHash requestHash,
        Action action,
        @Nullable Money amount,
        @Nullable String note,
        String resolvedBy,
        Instant resolvedAt) {

    /** What a person can do (FR-43). */
    public enum Action {
        /** The bank told a person that it did not pay. */
        CONFIRM_NOT_PAID(false),
        /** Take money back from the customer's balance. */
        RECOVER(true),
        /** Accept a loss. */
        WRITE_OFF(true),
        /** Give the customer money that is theirs. */
        PAY_CUSTOMER(true),
        /** A fee, for example. */
        EXPLAIN_ROW(false);

        private final boolean needsAmount;

        Action(boolean needsAmount) {
            this.needsAmount = needsAmount;
        }

        public boolean needsAmount() {
            return needsAmount;
        }
    }
}

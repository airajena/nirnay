package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Decisions;
import io.github.airajena.nirnay.core.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One row of the table {@code decision}.
 *
 * @param requestKey the same decision twice has the same key, so it counts once
 * @param decidedBy a person, or the rule that decided
 */
public record StoredDecision(
        UUID payoutId,
        Kind kind,
        Money amount,
        String requestKey,
        String decidedBy,
        @Nullable String note,
        Instant decidedAt) {

    public enum Kind {
        GIVEN_BACK,
        RECOVERED,
        WRITTEN_OFF
    }

    static Decisions sum(List<StoredDecision> stored) {
        Decisions sum = Decisions.NONE;
        for (StoredDecision decision : stored) {
            sum = switch (decision.kind) {
                case GIVEN_BACK -> sum.giveBack();
                case RECOVERED -> sum.recover(decision.amount);
                case WRITTEN_OFF -> sum.writeOff(decision.amount);
            };
        }
        return sum;
    }
}

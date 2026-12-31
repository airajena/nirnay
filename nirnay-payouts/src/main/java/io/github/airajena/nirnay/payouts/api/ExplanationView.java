package io.github.airajena.nirnay.payouts.api;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Books;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Ruling;
import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.core.Verdict;
import io.github.airajena.nirnay.payouts.ExplanationService.ExplainedAttempt;
import io.github.airajena.nirnay.payouts.ExplanationService.Explanation;
import io.github.airajena.nirnay.payouts.FactKind;
import io.github.airajena.nirnay.payouts.StoredDecision;
import io.github.airajena.nirnay.payouts.StoredFact;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Why a payout has its status, in words.
 *
 * @param books only for operators
 * @param openCase only for operators
 */
record ExplanationView(
        UUID id,
        Status status,
        boolean provisional,
        List<AttemptView> attempts,
        List<DecisionView> decisions,
        @Nullable BooksView books,
        @Nullable OpenCaseView openCase) {

    record OpenCaseView(long id, List<String> reasons) {}

    record AttemptView(int number, Verdict verdict, Ruling ruling, String because, List<MessageView> history) {}

    record MessageView(
            OffsetDateTime at, FactKind what, @Nullable Long amountPaise, String proves) {}

    /** @param by the rule that decided. A person is named only to operators */
    record DecisionView(
            OffsetDateTime at,
            StoredDecision.Kind what,
            long amountPaise,
            @Nullable String by) {}

    record BooksView(long customer, long hold, long bank, long loss, long risk) {

        static BooksView of(Books books) {
            return new BooksView(
                    books.balance(Account.CUSTOMER).paise(),
                    books.balance(Account.HOLD).paise(),
                    books.balance(Account.BANK).paise(),
                    books.balance(Account.LOSS).paise(),
                    books.balance(Account.RISK).paise());
        }
    }

    static ExplanationView of(Explanation explanation, boolean forOperator, ZoneId zone) {
        return new ExplanationView(
                explanation.payout().id(),
                explanation.payout().status(),
                explanation.payout().provisional(),
                explanation.attempts().stream()
                        .map(attempt -> attempt(attempt, zone))
                        .toList(),
                explanation.decisions().stream()
                        .map(decision -> decision(decision, forOperator, zone))
                        .toList(),
                forOperator ? BooksView.of(explanation.books()) : null,
                forOperator
                        ? explanation
                                .openCase()
                                .map(open -> new OpenCaseView(open.id(), open.reasons()))
                                .orElse(null)
                        : null);
    }

    private static AttemptView attempt(ExplainedAttempt explained, ZoneId zone) {
        return new AttemptView(
                explained.attempt().number(),
                explained.ruling().verdict(),
                explained.ruling(),
                explained.ruling().explanation(),
                explained.history().stream().map(fact -> message(fact, zone)).toList());
    }

    private static MessageView message(StoredFact fact, ZoneId zone) {
        Money amount = fact.amount();
        return new MessageView(
                at(fact.receivedAt(), zone),
                fact.kind(),
                amount == null ? null : amount.paise(),
                fact.kind().proves());
    }

    private static DecisionView decision(StoredDecision decision, boolean forOperator, ZoneId zone) {
        boolean decidedByRule = decision.kind() == StoredDecision.Kind.GIVEN_BACK;
        return new DecisionView(
                at(decision.decidedAt(), zone),
                decision.kind(),
                decision.amount().paise(),
                forOperator || decidedByRule ? decision.decidedBy() : null);
    }

    private static OffsetDateTime at(Instant time, ZoneId zone) {
        return time.atZone(zone).toOffsetDateTime();
    }
}

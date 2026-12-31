package io.github.airajena.nirnay.core;

import static io.github.airajena.nirnay.core.Examples.AMOUNT;
import static io.github.airajena.nirnay.core.Examples.GIVEN_BACK;
import static io.github.airajena.nirnay.core.Examples.payout;
import static io.github.airajena.nirnay.core.Examples.returned;
import static io.github.airajena.nirnay.core.Examples.settled;
import static io.github.airajena.nirnay.core.Fact.Signal.DECLINED;
import static io.github.airajena.nirnay.core.Fact.Signal.SUCCESS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The table of design §5.2, line by line. */
class BooksTest {

    private static final Attempt SILENCE = Attempt.of();
    private static final Attempt PAID = Attempt.of(settled(1, AMOUNT));
    private static final Attempt PAID_AND_RETURNED = Attempt.of(settled(1, AMOUNT), returned(2, AMOUNT));

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void followTheTable(String situation, Payout payout, int customer, int hold, int bank, int loss, int risk) {
        Books books = Books.target(payout);

        assertThat(rupees(books)).as(situation).containsExactly(customer, hold, bank, loss, risk);
    }

    static Stream<Arguments> followTheTable() {
        Decisions recovered = GIVEN_BACK.recover(AMOUNT);
        Attempt paidOneRupeeMore = Attempt.of(settled(1, Money.ofPaise(400_100)));
        return Stream.of(
                arguments("no attempt yet", payout(), 4_000, -4_000, 0, 0, 0),
                arguments("waiting for an answer", payout(SILENCE), 4_000, -4_000, 0, 0, 0),
                arguments("paid", payout(PAID), 4_000, 0, -4_000, 0, 0),
                arguments("paid according to a message", payout(Attempt.of(SUCCESS)), 4_000, 0, -4_000, 0, 0),
                arguments("failed, given back", payout(GIVEN_BACK, Attempt.of(DECLINED)), 0, 0, 0, 0, 0),
                arguments("refunded while in doubt", payout(GIVEN_BACK, SILENCE), 0, -4_000, 0, 0, 4_000),
                arguments("refunded, then paid", payout(GIVEN_BACK, PAID), 0, 0, -4_000, 0, 4_000),
                arguments("then recovered", payout(recovered, PAID), 4_000, 0, -4_000, 0, 0),
                arguments("or written off", payout(GIVEN_BACK.writeOff(AMOUNT), PAID), 0, 0, -4_000, 4_000, 0),
                arguments("recovered, then returned", payout(recovered, PAID_AND_RETURNED), 4_000, 0, 0, 0, -4_000),
                arguments("bank paid one rupee more", payout(paidOneRupeeMore), 4_000, 0, -4_001, 0, 1),
                arguments(
                        "return listed before its payment",
                        payout(GIVEN_BACK, Attempt.of(returned(2, AMOUNT))),
                        0,
                        0,
                        4_000,
                        0,
                        -4_000),
                arguments("paid twice", payout(PAID, PAID), 4_000, 0, -8_000, 0, 4_000));
    }

    @Test
    void aStrayReturnDoesNotHideAPaymentThatWasMade() {
        Books books = Books.target(payout(Attempt.of(returned(2, AMOUNT)), PAID));

        assertThat(rupees(books)).containsExactly(4_000, 0, 0, 0, -4_000);
    }

    @Test
    void lateSuccessAfterRefundMovesOnlyHoldAndBank() {
        Books refunded = Books.target(payout(GIVEN_BACK, SILENCE));
        Books paidAfterAll = Books.target(payout(GIVEN_BACK, PAID));

        assertThat(paidAfterAll.changesFrom(refunded))
                .isEqualTo(Map.of(Account.HOLD, AMOUNT, Account.BANK, AMOUNT.negated()));
    }

    @Test
    void postingTheSameThingTwiceChangesNothing() {
        Books books = Books.target(payout(PAID));

        assertThat(books.changesFrom(books)).isEmpty();
    }

    @Test
    void onlyOurOwnMoneyUsesTheRiskLimit() {
        assertThat(Books.target(payout(GIVEN_BACK, SILENCE)).moneyAtRisk()).isEqualTo(AMOUNT);
        assertThat(Books.target(payout(SILENCE)).moneyAtRisk()).isEqualTo(Money.ZERO);
        assertThat(Books.EMPTY.with(Account.RISK, AMOUNT.negated()).moneyAtRisk())
                .isEqualTo(Money.ZERO);
    }

    @Test
    void booksWithTheSameBalancesAreEqual() {
        Books rebuilt = Books.EMPTY
                .with(Account.LOSS, AMOUNT)
                .with(Account.LOSS, Money.ZERO)
                .with(Account.BANK, AMOUNT.negated())
                .with(Account.CUSTOMER, AMOUNT);
        Books paid = Books.target(payout(PAID));

        assertThat(rebuilt).isEqualTo(paid).hasSameHashCodeAs(paid).isNotEqualTo(Books.EMPTY);
        assertThat(paid).hasToString("Books{CUSTOMER=₹4000.00, BANK=-₹4000.00}");
    }

    @Test
    void refusesImpossibleInput() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Payout(Money.ZERO, List.of(), Decisions.NONE));
        assertThatIllegalArgumentException().isThrownBy(() -> Decisions.NONE.writeOff(AMOUNT.negated()));
    }

    private static List<Integer> rupees(Books books) {
        return Stream.of(Account.CUSTOMER, Account.HOLD, Account.BANK, Account.LOSS, Account.RISK)
                .map(account -> Math.toIntExact(books.balance(account).paise() / 100))
                .toList();
    }
}

package io.github.airajena.nirnay.core;

import static io.github.airajena.nirnay.core.Examples.returned;
import static io.github.airajena.nirnay.core.Examples.settled;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Fact.Signal;
import java.util.ArrayList;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/** What must hold for payouts that nobody thought of, with up to three attempts and any amounts. */
class PayoutProperties {

    private static final long LARGEST_AMOUNT = 1_000_000_000_00L;

    private final Resolver resolver = new Resolver(3);

    @Property
    void booksAlwaysAddUpToZero(@ForAll("payouts") Payout payout) {
        Books books = Books.target(payout);

        long sum = 0;
        for (Account account : Account.values()) {
            sum += books.balance(account).paise();
        }
        assertThat(sum).isZero();
    }

    @Property
    void postingTheDifferenceReachesTheTarget(@ForAll("payouts") Payout before, @ForAll("payouts") Payout after) {
        Books books = Books.target(before);
        Books target = Books.target(after);

        for (var change : target.changesFrom(books).entrySet()) {
            books = books.with(change.getKey(), books.balance(change.getKey()).plus(change.getValue()));
        }

        assertThat(books).isEqualTo(target);
    }

    /** G1: money is sent again only if every earlier attempt provably failed. */
    @Property
    void neverTriesAgainWithoutProof(@ForAll("payouts") Payout payout, @ForAll("moments") Moment moment) {
        if (resolver.resolve(payout, moment).nextAction() == NextAction.CREATE_ATTEMPT) {
            assertThat(payout.attempts())
                    .hasSizeLessThan(3)
                    .allSatisfy(attempt -> assertThat(attempt.verdict()).isEqualTo(Verdict.NOT_PAID));
            assertThat(payout.decisions().givenBack()).isFalse();
            assertThat(moment.canStillRetry()).isTrue();
        }
    }

    /** Money goes back without a limit only if the bank provably has not kept it. */
    @Property
    void givesBackOnlyWhatTheBankDidNotKeep(@ForAll("payouts") Payout payout, @ForAll("moments") Moment moment) {
        if (resolver.resolve(payout, moment).nextAction() == NextAction.GIVE_BACK) {
            Payout givenBack = new Payout(
                    payout.amount(), payout.attempts(), payout.decisions().giveBack());

            assertThat(payout.attempts())
                    .allSatisfy(attempt -> assertThat(attempt.verdict()).isIn(Verdict.NOT_PAID, Verdict.RETURNED));
            assertThat(Books.target(givenBack).balance(Account.HOLD)).isEqualTo(Money.ZERO);
        }
    }

    @Provide
    Arbitrary<Payout> payouts() {
        return Combinators.combine(amounts(), attempts().list().ofMaxSize(3), decisions())
                .as(Payout::new);
    }

    @Provide
    Arbitrary<Moment> moments() {
        return Arbitraries.of(Moment.EARLY, Moment.LATE, Moment.AFTER_DEADLINE);
    }

    private static Arbitrary<Money> amounts() {
        return Arbitraries.longs().between(1, LARGEST_AMOUNT).map(Money::ofPaise);
    }

    private static Arbitrary<Attempt> attempts() {
        Arbitrary<List<Signal>> signals = Arbitraries.of(Signal.class).list().ofMaxSize(3);
        Arbitrary<List<Fact>> rows = Combinators.combine(
                        Arbitraries.integers().between(1, 5), amounts(), Arbitraries.of(true, false))
                .as((row, amount, paid) -> paid ? settled(row, amount) : returned(row, amount))
                .list()
                .ofMaxSize(2);
        return Combinators.combine(signals, rows).as((some, more) -> {
            List<Fact> facts = new ArrayList<>(some);
            facts.addAll(more);
            return Attempt.of(facts);
        });
    }

    private static Arbitrary<Decisions> decisions() {
        return Combinators.combine(
                        Arbitraries.of(true, false),
                        amounts(),
                        amounts(),
                        Arbitraries.integers().between(0, 3))
                .as((givenBack, recovered, writtenOff, which) -> new Decisions(
                        givenBack,
                        (which & 1) == 0 ? Money.ZERO : recovered,
                        (which & 2) == 0 ? Money.ZERO : writtenOff));
    }
}

package io.github.airajena.nirnay.sim;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.sim.Compare.Contender;
import io.github.airajena.nirnay.sim.Compare.Score;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Faults;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The claims of docs/09 §5 that must stay true, on a small number of payouts. */
class CompareTest {

    private static final int PAYOUTS = 4_000;

    @ParameterizedTest
    @EnumSource
    void nirnayAndHoldAndWaitNeverPayTwiceAndHideNothing(BankType bank) {
        for (Contender contender : new Contender[] {Contender.HOLD_AND_WAIT, Contender.NIRNAY}) {
            Score score = score(contender, bank);

            assertThat(score.paidTwice()).isZero();
            assertThat(score.booksWrong()).isZero();
            assertThat(score.neverCertain()).isZero();
        }
    }

    @ParameterizedTest
    @EnumSource
    void nobodyWaitsPastTheDeadlineWithNirnay(BankType bank) {
        assertThat(score(Contender.NIRNAY, bank).lateForCustomer()).isZero();
        assertThat(score(Contender.HOLD_AND_WAIT, bank).lateForCustomer()).isPositive();
    }

    @Test
    void nirnayCompletesMoreIfTheBankHonoursExpiry() {
        assertThat(score(Contender.NIRNAY, BankType.C).completed())
                .isGreaterThan(score(Contender.HOLD_AND_WAIT, BankType.C).completed());
    }

    /** The rivals must be able to fail, or the comparison means nothing. */
    @Test
    void simpleDesignsPayTwiceOrLoseMoney() {
        assertThat(score(Contender.RETRY, BankType.D).paidTwice()).isPositive();
        assertThat(score(Contender.ASK_AND_RESEND, BankType.D).paidTwice()).isPositive();
        assertThat(score(Contender.REFUND_ON_TIMEOUT, BankType.D).refundedThenPaid())
                .isPositive();
        assertThat(score(Contender.REFUND_ON_TIMEOUT, BankType.D).booksWrong()).isPositive();
    }

    /** Ask and resend is a good design for a bank that recognises repeated references. The table has to show that. */
    @Test
    void askAndResendIsSafeIfTheBankRemembersReferences() {
        assertThat(score(Contender.ASK_AND_RESEND, BankType.A).paidTwice()).isZero();
    }

    private static Score score(Contender contender, BankType bank) {
        return Compare.score(contender, bank, Faults.UNRELIABLE, PAYOUTS);
    }
}

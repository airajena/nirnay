package io.github.airajena.nirnay.core;

import static io.github.airajena.nirnay.core.Examples.AMOUNT;
import static io.github.airajena.nirnay.core.Examples.ONE_RUPEE;
import static io.github.airajena.nirnay.core.Examples.returned;
import static io.github.airajena.nirnay.core.Examples.settled;
import static io.github.airajena.nirnay.core.Fact.Signal.ABSENT;
import static io.github.airajena.nirnay.core.Fact.Signal.CONFIRMED_NOT_PAID;
import static io.github.airajena.nirnay.core.Fact.Signal.DECLINED;
import static io.github.airajena.nirnay.core.Fact.Signal.NOT_FOUND_FINAL;
import static io.github.airajena.nirnay.core.Fact.Signal.NOT_SENT;
import static io.github.airajena.nirnay.core.Fact.Signal.REFUSED;
import static io.github.airajena.nirnay.core.Fact.Signal.SUCCESS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import io.github.airajena.nirnay.core.Fact.Signal;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The table of design §4, line by line. */
class RulingTest {

    @ParameterizedTest(name = "{0} is {1}, {2}")
    @MethodSource
    void followsTheTable(List<Fact> facts, Ruling ruling, Verdict verdict) {
        Attempt attempt = Attempt.of(facts);

        assertThat(attempt.ruling()).isEqualTo(ruling);
        assertThat(attempt.verdict()).isEqualTo(verdict);
    }

    static Stream<Arguments> followsTheTable() {
        Fact paid = settled(1, AMOUNT);
        Fact cameBack = returned(2, AMOUNT);
        return Stream.of(
                // Each line alone
                arguments(List.of(paid, cameBack), Ruling.FILE_SHOWS_RETURN, Verdict.RETURNED),
                arguments(List.of(paid), Ruling.FILE_SHOWS_PAYMENT, Verdict.PAID),
                arguments(List.of(ABSENT, CONFIRMED_NOT_PAID), Ruling.BANK_CONFIRMED_NOT_PAID, Verdict.NOT_PAID),
                arguments(List.of(SUCCESS, DECLINED), Ruling.EVIDENCE_CONFLICTS, Verdict.CONFLICT),
                arguments(List.of(SUCCESS), Ruling.BANK_REPORTED_SUCCESS, Verdict.PAID),
                arguments(List.of(DECLINED), Ruling.PROVEN_NOT_PAID, Verdict.NOT_PAID),
                arguments(List.of(), Ruling.NO_PROOF, Verdict.UNKNOWN),
                // A line beats the ones below it
                arguments(List.of(paid, DECLINED, ABSENT), Ruling.FILE_SHOWS_PAYMENT, Verdict.PAID),
                arguments(List.of(paid, CONFIRMED_NOT_PAID), Ruling.FILE_SHOWS_PAYMENT, Verdict.PAID),
                arguments(List.of(paid, cameBack, SUCCESS), Ruling.FILE_SHOWS_RETURN, Verdict.RETURNED),
                arguments(
                        List.of(SUCCESS, ABSENT, CONFIRMED_NOT_PAID), Ruling.BANK_CONFIRMED_NOT_PAID, Verdict.NOT_PAID),
                // Amounts decide between payment and return
                arguments(List.of(paid, returned(2, ONE_RUPEE)), Ruling.FILE_SHOWS_PAYMENT, Verdict.PAID),
                arguments(List.of(cameBack), Ruling.FILE_SHOWS_RETURN, Verdict.RETURNED));
    }

    @ParameterizedTest
    @EnumSource(names = {"NOT_SENT", "DECLINED", "REFUSED", "NOT_FOUND_FINAL", "ABSENT"})
    void everyProofAgainstASuccessIsAConflict(Signal proof) {
        assertThat(Attempt.of(proof).verdict()).isEqualTo(Verdict.NOT_PAID);
        assertThat(Attempt.of(proof, SUCCESS).verdict()).isEqualTo(Verdict.CONFLICT);
    }

    @Test
    void onlyAMissingFileRowMakesAConflictADeadEnd() {
        assertThat(Attempt.of(SUCCESS, ABSENT).isDeadEnd()).isTrue();
        assertThat(Attempt.of(SUCCESS, DECLINED, NOT_SENT, REFUSED, NOT_FOUND_FINAL)
                        .isDeadEnd())
                .isFalse();
        assertThat(Attempt.of(SUCCESS, ABSENT, settled(1, AMOUNT)).isDeadEnd()).isFalse();
        assertThat(Attempt.of(ABSENT).isDeadEnd()).isFalse();
    }

    @ParameterizedTest
    @EnumSource
    void isInDoubtOnlyWithoutAClearAnswer(Verdict verdict) {
        assertThat(verdict.isInDoubt()).isEqualTo(verdict == Verdict.UNKNOWN || verdict == Verdict.CONFLICT);
    }

    @ParameterizedTest
    @EnumSource
    void explainsItselfInOneSentence(Ruling ruling) {
        assertThat(ruling.explanation()).endsWith(".").hasSizeGreaterThan(20);
    }

    @Test
    void fileRowsNeedAPositiveAmount() {
        assertThatIllegalArgumentException().isThrownBy(() -> settled(1, Money.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> returned(1, ONE_RUPEE.negated()));
    }
}

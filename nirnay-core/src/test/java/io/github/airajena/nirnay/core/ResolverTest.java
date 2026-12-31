package io.github.airajena.nirnay.core;

import static io.github.airajena.nirnay.core.Examples.AMOUNT;
import static io.github.airajena.nirnay.core.Examples.GIVEN_BACK;
import static io.github.airajena.nirnay.core.Examples.ONE_RUPEE;
import static io.github.airajena.nirnay.core.Examples.payout;
import static io.github.airajena.nirnay.core.Examples.returned;
import static io.github.airajena.nirnay.core.Examples.settled;
import static io.github.airajena.nirnay.core.Fact.Signal.ABSENT;
import static io.github.airajena.nirnay.core.Fact.Signal.CONFIRMED_NOT_PAID;
import static io.github.airajena.nirnay.core.Fact.Signal.DECLINED;
import static io.github.airajena.nirnay.core.Fact.Signal.NOT_SENT;
import static io.github.airajena.nirnay.core.Fact.Signal.REFUSED;
import static io.github.airajena.nirnay.core.Fact.Signal.SUCCESS;
import static io.github.airajena.nirnay.core.Moment.AFTER_DEADLINE;
import static io.github.airajena.nirnay.core.Moment.EARLY;
import static io.github.airajena.nirnay.core.Moment.LATE;
import static io.github.airajena.nirnay.core.NextAction.CREATE_ATTEMPT;
import static io.github.airajena.nirnay.core.NextAction.GIVE_BACK;
import static io.github.airajena.nirnay.core.NextAction.REFUND_IN_DOUBT;
import static io.github.airajena.nirnay.core.NextAction.WAIT;
import static io.github.airajena.nirnay.core.ReviewReason.DEADLINE_MISSED;
import static io.github.airajena.nirnay.core.ReviewReason.MONEY_AT_RISK;
import static io.github.airajena.nirnay.core.ReviewReason.MONEY_OWED;
import static io.github.airajena.nirnay.core.ReviewReason.NO_FILE_WILL_SETTLE_IT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Next actions, review reasons and statuses of design §6. */
class ResolverTest {

    private static final Attempt SILENCE = Attempt.of();
    private static final Attempt FAILED = Attempt.of(DECLINED);
    private static final Attempt PAID = Attempt.of(settled(1, AMOUNT));
    private static final Attempt CAME_BACK = Attempt.of(settled(1, AMOUNT), returned(2, AMOUNT));
    private static final Attempt CONFLICT = Attempt.of(SUCCESS, DECLINED);
    private static final Attempt DEAD_END = Attempt.of(SUCCESS, ABSENT);

    private final Resolver resolver = new Resolver(3);

    @ParameterizedTest(name = "{0} {1}: {2}")
    @MethodSource
    void choosesTheNextAction(Payout payout, Moment moment, NextAction expected) {
        assertThat(resolver.resolve(payout, moment).nextAction()).isEqualTo(expected);
    }

    static Stream<Arguments> choosesTheNextAction() {
        return Stream.of(
                // 1. Nothing to do any more
                arguments(payout(PAID), AFTER_DEADLINE, WAIT),
                arguments(payout(GIVEN_BACK, FAILED), EARLY, WAIT),
                arguments(payout(GIVEN_BACK, SILENCE), AFTER_DEADLINE, WAIT),
                arguments(payout(CONFLICT, PAID), AFTER_DEADLINE, WAIT),
                // 2. and 3. In doubt
                arguments(payout(SILENCE), AFTER_DEADLINE, REFUND_IN_DOUBT),
                arguments(payout(CONFLICT), AFTER_DEADLINE, REFUND_IN_DOUBT),
                arguments(payout(SILENCE), EARLY, WAIT),
                arguments(payout(CONFLICT), EARLY, WAIT),
                arguments(payout(CONFLICT, FAILED), EARLY, WAIT),
                // 4. Another attempt would be pointless
                arguments(payout(CAME_BACK), EARLY, GIVE_BACK),
                arguments(payout(Attempt.of(REFUSED)), EARLY, GIVE_BACK),
                arguments(payout(Attempt.of(SUCCESS, ABSENT, CONFIRMED_NOT_PAID)), EARLY, GIVE_BACK),
                // 5. No attempt or no time left
                arguments(payout(FAILED, FAILED, FAILED), EARLY, GIVE_BACK),
                arguments(payout(FAILED), LATE, GIVE_BACK),
                arguments(payout(FAILED), AFTER_DEADLINE, GIVE_BACK),
                // 6. Try, or try again
                arguments(payout(), EARLY, CREATE_ATTEMPT),
                arguments(payout(FAILED), EARLY, CREATE_ATTEMPT),
                arguments(payout(Attempt.of(NOT_SENT), Attempt.of(ABSENT)), EARLY, CREATE_ATTEMPT));
    }

    @ParameterizedTest(name = "{0} {1}: {2}")
    @MethodSource
    void namesTheReasonsForAPerson(Payout payout, Moment moment, Set<ReviewReason> expected) {
        assertThat(resolver.resolve(payout, moment).reviewReasons()).isEqualTo(expected);
    }

    static Stream<Arguments> namesTheReasonsForAPerson() {
        Attempt cameBackPartly = Attempt.of(settled(1, AMOUNT), returned(2, ONE_RUPEE));
        return Stream.of(
                arguments(payout(SILENCE), EARLY, Set.of()),
                arguments(payout(CONFLICT), EARLY, Set.of()),
                arguments(payout(PAID), AFTER_DEADLINE, Set.of()),
                arguments(payout(GIVEN_BACK, SILENCE), AFTER_DEADLINE, Set.of()),
                arguments(payout(DEAD_END), EARLY, Set.of(NO_FILE_WILL_SETTLE_IT)),
                arguments(payout(SILENCE), AFTER_DEADLINE, Set.of(DEADLINE_MISSED)),
                arguments(payout(CONFLICT, PAID), AFTER_DEADLINE, Set.of()),
                arguments(payout(DEAD_END), AFTER_DEADLINE, Set.of(NO_FILE_WILL_SETTLE_IT, DEADLINE_MISSED)),
                arguments(payout(GIVEN_BACK, PAID), EARLY, Set.of(MONEY_AT_RISK)),
                arguments(payout(PAID, PAID), EARLY, Set.of(MONEY_AT_RISK)),
                arguments(payout(cameBackPartly), EARLY, Set.of(MONEY_OWED)),
                arguments(payout(GIVEN_BACK.recover(AMOUNT), CAME_BACK), EARLY, Set.of(MONEY_OWED)),
                arguments(payout(GIVEN_BACK.recover(AMOUNT), PAID), EARLY, Set.of()),
                arguments(payout(GIVEN_BACK.writeOff(AMOUNT), PAID), EARLY, Set.of()));
    }

    @ParameterizedTest(name = "{0}: {1}, provisional {2}")
    @MethodSource
    void tellsTheClientWhereThePayoutStands(Payout payout, Status status, boolean provisional) {
        Resolution resolution = resolver.resolve(payout, EARLY);

        assertThat(resolution.status()).isEqualTo(status);
        assertThat(resolution.provisional()).isEqualTo(provisional);
    }

    static Stream<Arguments> tellsTheClientWhereThePayoutStands() {
        return Stream.of(
                arguments(payout(), Status.PROCESSING, true),
                arguments(payout(SILENCE), Status.PROCESSING, true),
                arguments(payout(FAILED), Status.PROCESSING, true),
                arguments(payout(Attempt.of(SUCCESS)), Status.PAID, true),
                arguments(payout(PAID), Status.PAID, false),
                arguments(payout(CONFLICT, PAID), Status.PAID, true),
                arguments(payout(GIVEN_BACK, FAILED), Status.FAILED, false),
                arguments(payout(GIVEN_BACK, CAME_BACK), Status.RETURNED, false),
                arguments(payout(GIVEN_BACK, SILENCE), Status.REFUNDED, true),
                arguments(payout(GIVEN_BACK, PAID), Status.REFUNDED, false),
                arguments(payout(DEAD_END), Status.IN_REVIEW, true));
    }

    @Test
    void theLastAttemptIsTheConfiguredOne() {
        assertThat(new Resolver(1).resolve(payout(FAILED), EARLY).nextAction()).isEqualTo(GIVE_BACK);
        assertThat(new Resolver(1).resolve(payout(), EARLY).nextAction()).isEqualTo(CREATE_ATTEMPT);
        assertThatIllegalArgumentException().isThrownBy(() -> new Resolver(0));
    }

    @Test
    void aMomentCannotBeEarlyAndLate() {
        assertThat(new Moment(true, false)).isEqualTo(EARLY);
        assertThat(new Moment(false, false)).isEqualTo(LATE);
        assertThat(new Moment(false, true)).isEqualTo(AFTER_DEADLINE);
        assertThatIllegalArgumentException().isThrownBy(() -> new Moment(true, true));
    }
}

package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.payouts.PayoutService.Outcome;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** FR-1 to FR-4, below the HTTP API. */
class PayoutServiceTest extends ServiceTest {

    private static final Money BALANCE = Money.ofPaise(1_000_000);

    @Test
    void holdsTheMoneyAndCreatesTheFirstAttempt() {
        Client client = newClient(BALANCE);

        StoredPayout payout = accepted(client.order("k1", AMOUNT));

        assertThat(payout.status()).isEqualTo(Status.PROCESSING);
        assertThat(payout.provisional()).isTrue();
        assertThat(payout.refundDeadline()).isEqualTo(payout.createdAt().plus(Duration.ofHours(30)));
        assertThat(balanceOf(client)).isEqualTo(BALANCE.minus(AMOUNT));
        assertThat(ledger(payout.id(), Account.CUSTOMER)).isEqualTo(AMOUNT);
        assertThat(ledger(payout.id(), Account.HOLD)).isEqualTo(AMOUNT.negated());
        assertThat(attemptsOf(payout.id())).hasSize(1);
    }

    /** The attempt keeps what follows from the profile of this moment, even if the profile changes tomorrow. */
    @Test
    void anAttemptKeepsItsProfileVersion() {
        StoredPayout payout = accepted(newClient(BALANCE).order("k1", AMOUNT));

        var attempt = owner.sql("""
                        SELECT profile_version, send_before - created_at = '1 min' AS valid,
                               listed_from = (created_at AT TIME ZONE 'Asia/Kolkata')::DATE AS from_ok,
                               listed_until = ((created_at + INTERVAL '6 h') AT TIME ZONE 'Asia/Kolkata')::DATE AS until_ok
                          FROM attempt WHERE payout_id = ?
                        """).param(payout.id()).query().singleRow();

        assertThat(attempt)
                .containsEntry("profile_version", 1)
                .containsEntry("valid", true)
                .containsEntry("from_ok", true)
                .containsEntry("until_ok", true);
    }

    @Test
    void theSameOrderAgainReturnsTheSamePayoutAsItIsNow() {
        Client client = newClient(BALANCE);
        StoredPayout first = accepted(client.order("k1", AMOUNT));
        facts.learn(StoredFact.message(
                attemptsOf(first.id()).getFirst(),
                FactKind.SUCCESS,
                StoredFact.Source.REPLY,
                "reply",
                first.createdAt()));

        StoredPayout second = accepted(client.order("k1", AMOUNT));

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.status()).isEqualTo(Status.PAID);
        assertThat(balanceOf(client)).isEqualTo(BALANCE.minus(AMOUNT));
    }

    @Test
    void refusesTheSameKeyForADifferentOrder() {
        Client client = newClient(BALANCE);
        accepted(client.order("k1", AMOUNT));

        assertThat(payouts.request(client.order("k1", AMOUNT.plus(Money.ofPaise(1)))))
                .isEqualTo(new Outcome.KeyReused());
    }

    @Test
    void differentClientsCanUseTheSameKey() {
        StoredPayout one = accepted(newClient(BALANCE).order("k1", AMOUNT));
        StoredPayout other = accepted(newClient(BALANCE).order("k1", AMOUNT));

        assertThat(one.id()).isNotEqualTo(other.id());
    }

    /** FR-3: refused, and nothing is left behind. So the key can be used again after the customer pays in. */
    @Test
    void tooLittleMoneyChangesNothing() {
        Client client = newClient(AMOUNT.minus(Money.ofPaise(1)));

        assertThatExceptionOfType(InsufficientBalanceException.class)
                .isThrownBy(() -> payouts.request(client.order("k1", AMOUNT)));

        assertThat(balanceOf(client)).isEqualTo(AMOUNT.minus(Money.ofPaise(1)));
        assertThat(payoutsOf(client)).isZero();

        owner.sql("UPDATE account SET available_paise = available_paise + 1 WHERE id = ?")
                .param(client.account())
                .update();
        accepted(client.order("k1", AMOUNT));
        assertThat(balanceOf(client)).isEqualTo(Money.ZERO);
    }

    @Test
    void refusesUnknownBanksAndForeignAccounts() {
        Client client = newClient(BALANCE);
        Client other = newClient(BALANCE);
        var order = client.order("k1", AMOUNT);

        assertThat(payouts.request(
                        new PayoutService.Order(client.name(), "k1", client.account(), AMOUNT, "BANK_X", "ben_1")))
                .isEqualTo(new Outcome.UnknownBank());
        assertThat(payouts.request(
                        new PayoutService.Order(client.name(), "k1", other.account(), AMOUNT, BANK, "ben_1")))
                .isEqualTo(new Outcome.UnknownAccount());
        assertThat(payouts.request(
                        new PayoutService.Order(client.name(), "k1", UUID.randomUUID(), AMOUNT, BANK, "ben_1")))
                .isEqualTo(new Outcome.UnknownAccount());
        assertThat(accepted(order).status()).isEqualTo(Status.PROCESSING);
    }

    static long payoutsOf(Client client) {
        return owner.sql("SELECT count(*) FROM payout WHERE client_id = ?")
                .param(client.name())
                .query(Long.class)
                .single();
    }
}

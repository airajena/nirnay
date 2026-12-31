package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.messaging.Outbox;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Things that happen at the same moment (docs/08 §6). */
class RacesTest extends ServiceTest {

    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00Z");

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private EvidenceStore evidence;

    @Autowired
    private Evaluator evaluator;

    @Autowired
    private Outbox outbox;

    @RepeatedTest(20)
    void equalRequestsAtOnceCreateOnePayout() throws InterruptedException {
        Client client = newClient(Money.ofPaise(10_000_000));

        List<UUID> ids =
                Race.run(8, _ -> () -> accepted(client.order("k1", AMOUNT)).id());

        assertThat(ids).hasSize(8).containsOnly(ids.getFirst());
        assertThat(balanceOf(client)).isEqualTo(Money.ofPaise(10_000_000).minus(AMOUNT));
    }

    @RepeatedTest(5)
    void fiftyPayoutsCannotSpendTheMoneyOfTen() throws InterruptedException {
        Client client = newClient(Money.ofPaise(10 * AMOUNT.paise()));

        List<Boolean> accepted = Race.run(50, i -> () -> {
            try {
                payouts.request(client.order("k" + i, AMOUNT));
                return true;
            } catch (InsufficientBalanceException e) {
                return false;
            }
        });

        assertThat(accepted).filteredOn(ok -> ok).hasSize(10);
        assertThat(balanceOf(client)).isEqualTo(Money.ZERO);
        assertThat(PayoutServiceTest.payoutsOf(client)).isEqualTo(10);
    }

    /** S6: a callback and a file row arrive together. The books must show the file, whoever comes first. */
    @RepeatedTest(20)
    void factsForOnePayoutWaitForEachOther() throws InterruptedException {
        assertThat(bankAfterTwoFactsAtOnce(facts)).isEqualTo(Money.ofPaise(-400_100));
    }

    /** The planted mistake "skip the payout lock" (docs/08 §5). Without it, the test above would prove nothing. */
    @Test
    void withoutTheLockTheBooksGoWrong() throws InterruptedException {
        PayoutStore withoutLock = new PayoutStore(jdbc) {
            @Override
            StoredPayout lock(UUID id) {
                return find(id).orElseThrow();
            }
        };
        FactService careless =
                new FactService(transaction, withoutLock, evidence, evaluator, outbox, Clock.systemUTC());

        int wrong = 0;
        for (int i = 0; i < 50 && wrong == 0; i++) {
            wrong += bankAfterTwoFactsAtOnce(careless).equals(Money.ofPaise(-400_100)) ? 0 : 1;
        }

        assertThat(wrong).isPositive();
    }

    private Money bankAfterTwoFactsAtOnce(FactService service) throws InterruptedException {
        UUID payout = accepted(newClient(AMOUNT).order("k1", AMOUNT)).id();
        UUID attempt = attemptsOf(payout).getFirst();
        List<StoredFact> together = List.of(
                StoredFact.message(attempt, FactKind.SUCCESS, StoredFact.Source.CALLBACK, "c-1", NOW),
                StoredFact.fileRow(
                        attempt,
                        FactKind.SETTLED,
                        Money.ofPaise(400_100),
                        new RowId(LocalDate.of(2027, 1, 10), 1),
                        NOW));
        Race.run(2, i -> () -> {
            service.learn(together.get(i));
            return true;
        });
        return ledger(payout, Account.BANK);
    }
}

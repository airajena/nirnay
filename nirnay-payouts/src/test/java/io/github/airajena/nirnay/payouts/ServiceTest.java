package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.messaging.testing.Infrastructure;
import io.github.airajena.nirnay.payouts.PayoutService.Order;
import io.github.airajena.nirnay.payouts.PayoutService.Outcome;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The whole service on a real PostgreSQL and a real Kafka. All tests share one database, so each works with a client of its own.
 *
 * <p>The service runs as a user with few rights, exactly as in production. {@link #owner} is the user of the migrations.
 */
@SpringBootTest(classes = PayoutsApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
public abstract class ServiceTest {

    protected static final Money AMOUNT = Money.ofPaise(400_000);
    protected static final String BANK = "BANK_C";
    protected static final String FILE_KEY = "file-key-for-tests-0123456789abcdefghi";

    /** Sees and changes everything. For preparing data and for looking at the result. */
    protected static final JdbcClient owner = Infrastructure.OWNER;

    private static final AtomicInteger NUMBER = new AtomicInteger();

    @Autowired
    protected PayoutService payouts;

    @Autowired
    protected FactService facts;

    @DynamicPropertySource
    static void connect(DynamicPropertyRegistry settings) {
        Infrastructure.connect(settings);
        settings.add("nirnay.files.key", () -> FILE_KEY);
        // The tests of files start every step themselves.
        settings.add("nirnay.files.fetch-every", () -> "1h");
        settings.add("nirnay.files.apply-every", () -> "1h");
    }

    /** A client with one account. */
    protected record Client(String name, UUID account) {

        public Order order(String key, Money amount) {
            return order(key, amount, BANK);
        }

        public Order order(String key, Money amount, String bank) {
            return new Order(name, key, account, amount, bank, "ben_1");
        }
    }

    protected static Client newClient(Money balance) {
        addBank(BANK);
        Client client = new Client("client-" + NUMBER.incrementAndGet(), UUID.randomUUID());
        owner.sql("INSERT INTO account (id, client_id, available_paise) VALUES (:id, :client, :balance)")
                .param("id", client.account())
                .param("client", client.name())
                .param("balance", balance.paise())
                .update();
        return client;
    }

    /** A bank like type C of the simulation: it honours expiry. */
    protected static void addBank(String bank) {
        owner.sql("INSERT INTO bank_risk (bank_code, limit_paise) VALUES (:bank, 0) ON CONFLICT DO NOTHING")
                .param("bank", bank)
                .update();
        owner.sql("""
                INSERT INTO bank_profile VALUES (:bank, 1, TRUE, '1 min', '1 min', '6 h')
                ON CONFLICT DO NOTHING
                """).param("bank", bank).update();
    }

    /** How much money may be at risk because of refunds in doubt. */
    protected static void setRiskLimit(String bank, Money limit) {
        owner.sql("UPDATE bank_risk SET limit_paise = ? WHERE bank_code = ?")
                .params(limit.paise(), bank)
                .update();
    }

    protected static Money openRisk(String bank) {
        return paise("SELECT used_paise FROM bank_risk WHERE bank_code = ?", bank);
    }

    protected StoredPayout accepted(Order order) {
        return ((Outcome.Accepted) payouts.request(order)).payout();
    }

    protected static Money balanceOf(Client client) {
        return paise("SELECT available_paise FROM account WHERE id = ?", client.account());
    }

    /** What the ledger says, added up by the database and not by our code. */
    protected static Money ledger(UUID payoutId, Account account) {
        return paise(
                "SELECT coalesce(sum(delta_paise), 0) FROM ledger_entry WHERE payout_id = ? AND account = ?",
                payoutId,
                account.name());
    }

    protected static List<UUID> attemptsOf(UUID payoutId) {
        return owner.sql("SELECT id FROM attempt WHERE payout_id = ? ORDER BY number")
                .param(payoutId)
                .query(UUID.class)
                .list();
    }

    private static Money paise(String sql, Object... params) {
        return Money.ofPaise(owner.sql(sql).params(params).query(Long.class).single());
    }
}

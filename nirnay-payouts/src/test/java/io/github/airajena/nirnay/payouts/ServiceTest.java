package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.payouts.PayoutService.Order;
import io.github.airajena.nirnay.payouts.PayoutService.Outcome;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The whole service on a real PostgreSQL and a real Kafka. All tests share one database, so each works with a client of its own.
 *
 * <p>The service runs as a user with few rights, exactly as in production. {@link #owner} is the user of the migrations.
 */
@SpringBootTest(classes = PayoutsApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
public abstract class ServiceTest {

    protected static final Money AMOUNT = Money.ofPaise(400_000);
    protected static final String BANK = "BANK_C";

    private static final String APP_USER = "nirnay_payouts";
    private static final String APP_PASSWORD = "only-for-tests";

    // Removed by Testcontainers when the JVM ends.
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0")
            // One small broker is enough, and Docker may have little memory.
            .withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m");

    /** Sees and changes everything. For preparing data and for looking at the result. */
    protected static final JdbcClient owner;

    static {
        Startables.deepStart(POSTGRES, KAFKA).join();
        owner = JdbcClient.create(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        owner.sql("CREATE ROLE " + APP_USER + " LOGIN PASSWORD '" + APP_PASSWORD + "'")
                .update();
    }

    private static final AtomicInteger NUMBER = new AtomicInteger();

    @Autowired
    protected PayoutService payouts;

    @Autowired
    protected FactService facts;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry settings) {
        settings.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        settings.add("spring.datasource.username", () -> APP_USER);
        settings.add("spring.datasource.password", () -> APP_PASSWORD);
        // One test freezes the database and has to wait this long.
        settings.add("spring.datasource.hikari.data-source-properties.socketTimeout", () -> "2");
        settings.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        settings.add("spring.flyway.user", POSTGRES::getUsername);
        settings.add("spring.flyway.password", POSTGRES::getPassword);
    }

    /** A client with one account. */
    protected record Client(String name, UUID account) {

        Order order(String key, Money amount) {
            return new Order(name, key, account, amount, BANK, "ben_1");
        }
    }

    protected static Client newClient(Money balance) {
        addBank();
        Client client = new Client("client-" + NUMBER.incrementAndGet(), UUID.randomUUID());
        owner.sql("INSERT INTO account (id, client_id, available_paise) VALUES (:id, :client, :balance)")
                .param("id", client.account())
                .param("client", client.name())
                .param("balance", balance.paise())
                .update();
        return client;
    }

    /** A bank like type C of the simulation: it honours expiry. */
    private static void addBank() {
        owner.sql("INSERT INTO bank_risk (bank_code, limit_paise) VALUES (:bank, 0) ON CONFLICT DO NOTHING")
                .param("bank", BANK)
                .update();
        owner.sql("""
                INSERT INTO bank_profile VALUES (:bank, 1, TRUE, '1 min', '1 min', '6 h', '{90 s, 10 min, 110 min}', 40)
                ON CONFLICT DO NOTHING
                """).param("bank", BANK).update();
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

package io.github.airajena.nirnay.messaging.testing;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zaxxer.hikari.HikariDataSource;
import java.net.InetSocketAddress;
import java.net.URI;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One PostgreSQL and one Kafka for all tests of a module, in containers that are gone when the JVM ends.
 *
 * <p>A machine without enough memory for Docker can offer its own throwaway servers instead: {@code
 * NIRNAY_TEST_POSTGRES=127.0.0.1:25432} with a superuser {@code test}, and {@code NIRNAY_TEST_KAFKA=127.0.0.1:59092}.
 * Tests that freeze a server are skipped then, so CI always uses containers.
 */
public final class Infrastructure {

    private static final @Nullable String OWN_POSTGRES = System.getenv("NIRNAY_TEST_POSTGRES");
    private static final @Nullable String OWN_KAFKA = System.getenv("NIRNAY_TEST_KAFKA");

    public static final String OWNER_NAME = "test";
    public static final String APP_USER = "nirnay_app";
    /** Of both users. */
    public static final String PASSWORD = "only-for-tests";

    // Empty with own servers. Even creating the objects would look for Docker.
    private static final @Nullable PostgreSQLContainer POSTGRES;
    private static final @Nullable KafkaContainer KAFKA;

    private static final String DATABASE_URL;
    private static final String KAFKA_SERVERS;

    private static final HikariDataSource DATABASE = new HikariDataSource();

    /**
     * The service runs as a user with few rights, exactly as in production. This one runs the migrations, sees
     * everything and changes everything.
     */
    public static final JdbcClient OWNER;

    static {
        if (OWN_POSTGRES != null && OWN_KAFKA != null) {
            POSTGRES = null;
            KAFKA = null;
            DATABASE_URL = newDatabaseOn(OWN_POSTGRES);
            KAFKA_SERVERS = OWN_KAFKA;
        } else {
            var postgres = new PostgreSQLContainer("postgres:17")
                    .withUsername(OWNER_NAME)
                    .withPassword(PASSWORD);
            var kafka = new KafkaContainer("apache/kafka:4.4.0")
                    // One small broker is enough, and Docker may have little memory.
                    .withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m");
            Startables.deepStart(postgres, kafka).join();
            POSTGRES = postgres;
            KAFKA = kafka;
            DATABASE_URL = postgres.getJdbcUrl();
            KAFKA_SERVERS = kafka.getBootstrapServers();
        }
        // Opening a connection for every statement would take most of the time.
        DATABASE.setJdbcUrl(DATABASE_URL);
        DATABASE.setUsername(OWNER_NAME);
        DATABASE.setPassword(PASSWORD);
        OWNER = JdbcClient.create(DATABASE);
        OWNER.sql("DROP ROLE IF EXISTS " + APP_USER).update();
        OWNER.sql("CREATE ROLE " + APP_USER + " LOGIN PASSWORD '" + PASSWORD + "'")
                .update();
    }

    private Infrastructure() {}

    /** Points a service at the servers. */
    public static void connect(DynamicPropertyRegistry settings) {
        settings.add("spring.datasource.url", () -> DATABASE_URL);
        settings.add("spring.datasource.username", () -> APP_USER);
        settings.add("spring.datasource.password", () -> PASSWORD);
        // Tests that freeze the database have to wait this long.
        settings.add("spring.datasource.hikari.data-source-properties.socketTimeout", () -> "2");
        settings.add("spring.kafka.bootstrap-servers", () -> KAFKA_SERVERS);
        settings.add("management.server.port", () -> "0");
        settings.add("spring.flyway.user", () -> OWNER_NAME);
        settings.add("spring.flyway.password", () -> PASSWORD);
    }

    /** For tests of plain SQL, with all rights. */
    public static DataSource database() {
        return DATABASE;
    }

    /** Where PostgreSQL listens, for tests that put something in between. */
    public static InetSocketAddress postgres() {
        URI url = URI.create(DATABASE_URL.substring("jdbc:".length()));
        return new InetSocketAddress(url.getHost(), url.getPort());
    }

    /** Creates one more empty database on the same server. */
    public static void createDatabase(String name) {
        OWNER.sql("CREATE DATABASE " + name).update();
    }

    /** Also closes the connections of others. */
    public static void dropDatabase(String name) {
        OWNER.sql("DROP DATABASE " + name + " WITH (FORCE)").update();
    }

    public static String kafkaServers() {
        return KAFKA_SERVERS;
    }

    public static void whileDatabaseIsFrozen(Runnable action) {
        whileFrozen(POSTGRES, action);
    }

    public static void whileKafkaIsFrozen(Runnable action) {
        whileFrozen(KAFKA, action);
    }

    private static void whileFrozen(@Nullable GenericContainer<?> container, Runnable action) {
        assumeTrue(container != null, "only a container can be frozen");
        requireNonNull(container);
        var docker = container.getDockerClient();
        docker.pauseContainerCmd(container.getContainerId()).exec();
        try {
            action.run();
        } finally {
            docker.unpauseContainerCmd(container.getContainerId()).exec();
        }
    }

    /** Every run gets an empty database. The server itself is thrown away later. */
    private static String newDatabaseOn(String server) {
        String name = "nirnay_" + System.currentTimeMillis();
        JdbcClient admin = JdbcClient.create(
                new DriverManagerDataSource("jdbc:postgresql://" + server + "/postgres", OWNER_NAME, PASSWORD));
        // Rights in older databases would keep the role alive.
        admin.sql("SELECT datname FROM pg_database WHERE datname LIKE 'nirnay\\_%'")
                .query(String.class)
                .list()
                .forEach(old ->
                        admin.sql("DROP DATABASE " + old + " WITH (FORCE)").update());
        admin.sql("CREATE DATABASE " + name).update();
        return "jdbc:postgresql://" + server + "/" + name;
    }
}

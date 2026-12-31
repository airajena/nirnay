package io.github.airajena.nirnay.system;

import static org.awaitility.Awaitility.await;

import io.github.airajena.nirnay.messaging.testing.Infrastructure;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.node.ObjectNode;

/**
 * Two copies of each service, the simulated banks, and a network between them that can be disturbed. Every run has its
 * own databases. Kafka stays the same, but each run starts reading where the last one stopped writing.
 *
 * <p>Hours become seconds: the banks live 7200 times faster than we do, and our own waiting times are shortened to fit.
 */
final class RunningSystem implements AutoCloseable {

    static final List<String> BANKS = List.of("BANK_A", "BANK_B", "BANK_C", "BANK_D");

    /** What a run is for. */
    enum Purpose {
        /** Two copies of each service with short waiting times, behind links that can be disturbed. */
        CHAOS,
        /** One copy of each service with the settings of production, and nothing in between that costs time. */
        LOAD
    }

    static final Duration REFUND_DEADLINE = Duration.ofSeconds(14);
    static final Duration LAST_ATTEMPT_BEFORE_DEADLINE = Duration.ofSeconds(7);
    /** The longest a request travels: six hours of the bank. */
    static final Duration LONGEST_TRAVEL = Duration.ofSeconds(3);

    private static final int BANK_SPEED = 7200;
    /** An answer takes 5 to 300 milliseconds on its way. */
    private static final int BANK_SPEED_UNDER_LOAD = 10;

    private static final String PAYMENT_KEY = "payment-key-for-tests-0123456789abcdef";
    private static final String FILE_KEY = "file-key-for-tests-0123456789abcdefghi";
    private static final String CALLBACK_SECRET = "callback-secret-for-tests-0123456789abc";

    private static final AtomicInteger NEXT_PORT =
            new AtomicInteger(ThreadLocalRandom.current().nextInt(12_000, 22_000));

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(1))
            .build();
    private final List<Runnable> toClose = new ArrayList<>();
    private final Purpose purpose;
    private final List<String> databases;
    private final Copy bankService;

    final List<Copy> payouts;
    final List<Copy> gateways;
    final List<Link> links;
    final Link payoutsToDatabase;

    /** What clients and operators call. */
    final Http api;
    /** Everything the simulated banks can be told, and their own record. */
    final Http bank;
    /** Where the banks report their results. */
    final Http callbacks;

    final JdbcClient payoutsDatabase;
    final JdbcClient gatewayDatabase;

    RunningSystem(long seed, Path logs) {
        this(seed, logs, Purpose.CHAOS);
    }

    RunningSystem(long seed, Path logs, Purpose purpose) {
        this.purpose = purpose;
        try {
            Files.createDirectories(logs);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String run = "nirnay_run_" + System.currentTimeMillis();
        databases = List.of(run + "_payouts", run + "_gateway");
        databases.forEach(Infrastructure::createDatabase);
        payoutsDatabase = databaseOwner(databases.get(0));
        gatewayDatabase = databaseOwner(databases.get(1));
        List.of("nirnay-payouts", "nirnay-gateway").forEach(service -> startReadingHere(run + "-" + service));

        int bankPort = freePort();
        List<Integer> gatewayPorts = freePorts();
        List<Integer> payoutsPorts = freePorts();
        Link toBank = link("bank", List.of(bankPort));
        Link toGateways = link("callbacks", gatewayPorts);
        callbacks = new Http(http, portOf(toGateways, gatewayPorts.getFirst()));
        Link clients = link("clients", payoutsPorts);
        payoutsToDatabase = linkToDatabase("payouts-database");
        Link gatewayToDatabase = linkToDatabase("gateway-database");
        links = List.of(toBank, toGateways, clients, payoutsToDatabase, gatewayToDatabase);
        bank = new Http(http, bankPort);
        api = new Http(http, portOf(clients, payoutsPorts.getFirst()));

        Map<String, String> secrets = new HashMap<>();
        BANKS.forEach(code -> secrets.put("NIRNAY_CALLBACK_SECRET_" + code.substring(5), CALLBACK_SECRET));

        Map<String, String> bankSettings = new HashMap<>(secrets);
        bankSettings.put("NIRNAY_BANK_SEED", Long.toString(seed));
        bankSettings.put("NIRNAY_BANK_SPEED", Integer.toString(isLoad() ? BANK_SPEED_UNDER_LOAD : BANK_SPEED));
        bankSettings.put("NIRNAY_BANK_PAYMENT_KEY", PAYMENT_KEY);
        bankSettings.put("NIRNAY_BANK_FILE_KEY", FILE_KEY);
        bankSettings.put(
                "NIRNAY_CALLBACK_URL",
                "http://127.0.0.1:" + portOf(toGateways, gatewayPorts.getFirst()) + "/callbacks");
        bankSettings.put("NIRNAY_BANK_PORT", Integer.toString(bankPort));
        bankService = copy("bank", "bank", bankPort, bankSettings, List.of("--nirnay.bank.hang-for=3s"), logs);

        String bankUrl = "http://127.0.0.1:" + portOf(toBank, bankPort) + "/banks";
        payouts = copies(
                "payouts",
                payoutsPorts,
                Map.of("NIRNAY_BANK_URL", bankUrl, "NIRNAY_BANK_FILE_KEY", FILE_KEY),
                List.of(
                        "--nirnay.payouts.refund-deadline=" + REFUND_DEADLINE,
                        "--nirnay.payouts.last-attempt-before-deadline=" + LAST_ATTEMPT_BEFORE_DEADLINE,
                        "--nirnay.payouts.pauses-after-not-sent=500ms,1s",
                        "--nirnay.payouts.timers-every=200ms",
                        "--nirnay.files.fetch-every=500ms",
                        "--nirnay.files.apply-every=300ms",
                        // The days of the bank run ahead of ours, because the test ends them by hand.
                        "--nirnay.files.newest-age-days=-3",
                        "--nirnay.files.check-again-every=2s"),
                payoutsToDatabase,
                logs);
        secrets.put("NIRNAY_BANK_URL", bankUrl);
        secrets.put("NIRNAY_BANK_PAYMENT_KEY", PAYMENT_KEY);
        gateways = copies(
                "gateway",
                gatewayPorts,
                secrets,
                List.of(
                        "--nirnay.gateway.checks-after=1500ms,4s,8s",
                        "--nirnay.gateway.call-timeout=2s",
                        "--nirnay.gateway.probe-every=1s",
                        "--nirnay.gateway.slow-return=3s"),
                gatewayToDatabase,
                logs);
    }

    /** What must never be in a log (NFR-10). */
    static List<String> secrets() {
        return List.of(
                PAYMENT_KEY,
                FILE_KEY,
                CALLBACK_SECRET,
                Infrastructure.PASSWORD,
                Customers.OPERATOR_KEY,
                Customers.CLIENT_KEY_START,
                Customers.BENEFICIARY);
    }

    void start() {
        bankService.start();
        services().forEach(Copy::start);
        await().atMost(Duration.ofSeconds(90))
                .until(() -> bankService.isHealthy() && services().stream().allMatch(Copy::isHealthy));
    }

    /** What can be killed. The banks are not ours, and their record would be gone. */
    List<Copy> services() {
        List<Copy> all = new ArrayList<>(payouts);
        all.addAll(gateways);
        return all;
    }

    /** From now on this bank does what it should, except that its files may be cut off. */
    void makeReliable(String code, int cutOffFile) {
        String path = "/control/banks/" + code;
        ObjectNode faults = (ObjectNode) bank.sure("GET", path, "").get("faults");
        List.copyOf(faults.propertyNames()).forEach(name -> faults.put(name, 0));
        faults.put("paid", 1).put("answered", 1).put("cutOffFile", cutOffFile);
        bank.sure("PUT", path + "/faults", faults.toString());
    }

    private boolean isLoad() {
        return purpose == Purpose.LOAD;
    }

    private int portOf(Link link, int behindIt) {
        return isLoad() ? behindIt : link.port();
    }

    private List<Integer> freePorts() {
        return isLoad() ? List.of(freePort()) : List.of(freePort(), freePort());
    }

    private List<Copy> copies(
            String service,
            List<Integer> ports,
            Map<String, String> settings,
            List<String> options,
            Link database,
            Path logs) {
        String name = databases.get(service.equals("payouts") ? 0 : 1);
        int databasePort = portOf(database, Infrastructure.postgres().getPort());
        Map<String, String> all = new HashMap<>(settings);
        all.put("NIRNAY_DB_URL", "jdbc:postgresql://127.0.0.1:" + databasePort + "/" + name);
        all.put("NIRNAY_DB_USER", Infrastructure.APP_USER);
        all.put("NIRNAY_DB_PASSWORD", Infrastructure.PASSWORD);
        all.put("NIRNAY_DB_OWNER", Infrastructure.OWNER_NAME);
        all.put("NIRNAY_DB_OWNER_PASSWORD", Infrastructure.PASSWORD);
        all.put("NIRNAY_KAFKA", Infrastructure.kafkaServers());
        List<String> allOptions = new ArrayList<>(isLoad() ? List.of() : options);
        if (isLoad() && service.equals("gateway")) {
            allOptions.add("--nirnay.gateway.calls-per-bank=" + Integer.getInteger("nirnay.load.calls", 64));
        }
        allOptions.add("--spring.kafka.consumer.group-id=" + name.replaceAll("_[a-z]+$", "") + "-nirnay-" + service);
        if (!isLoad()) {
            // Kafka gives the work of a dead copy to the other one after this time.
            allOptions.add("--spring.kafka.consumer.properties.session.timeout.ms=6000");
            allOptions.add("--spring.kafka.consumer.properties.heartbeat.interval.ms=1000");
            allOptions.add("--nirnay.metrics.every=500ms");
            allOptions.add("--spring.datasource.hikari.maximum-pool-size=8");
            allOptions.add("--spring.datasource.hikari.data-source-properties.socketTimeout=5");
        }
        List<Copy> copies = new ArrayList<>();
        for (int port : ports) {
            Map<String, String> own = new HashMap<>(all);
            own.put("NIRNAY_PORT", Integer.toString(port));
            int healthPort = freePort();
            own.put("NIRNAY_MANAGEMENT_PORT", Integer.toString(healthPort));
            copies.add(copy(service, service + "-" + (copies.size() + 1), healthPort, own, allOptions, logs));
        }
        return copies;
    }

    private Copy copy(
            String service,
            String name,
            int healthPort,
            Map<String, String> settings,
            List<String> options,
            Path logs) {
        Copy copy =
                new Copy(service, name, healthPort, isLoad() ? Copy.FAST : Copy.SMALL, settings, options, logs, http);
        toClose.add(copy::close);
        return copy;
    }

    private Link link(String name, List<Integer> ports) {
        Link link = new Link(name, ports.stream().map(Link::local).toList());
        toClose.add(link::close);
        return link;
    }

    private Link linkToDatabase(String name) {
        Link link = new Link(name, List.of(Infrastructure.postgres()));
        toClose.add(link::close);
        return link;
    }

    private static JdbcClient databaseOwner(String database) {
        var server = Infrastructure.postgres();
        return JdbcClient.create(new DriverManagerDataSource(
                "jdbc:postgresql://" + server.getHostString() + ":" + server.getPort() + "/" + database,
                Infrastructure.OWNER_NAME,
                Infrastructure.PASSWORD));
    }

    /** Messages of earlier runs are about payouts that nobody knows any more. */
    private static void startReadingHere(String group) {
        Properties settings = new Properties();
        settings.put(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, Infrastructure.kafkaServers());
        try (Admin admin = Admin.create(settings)) {
            var topics = admin.describeTopics(admin.listTopics().names().get())
                    .allTopicNames()
                    .get();
            var partitions = topics.values().stream()
                    .flatMap(topic -> topic.partitions().stream()
                            .map(partition -> new TopicPartition(topic.name(), partition.partition())))
                    .collect(Collectors.toMap(Function.identity(), _ -> OffsetSpec.latest()));
            if (!partitions.isEmpty()) {
                var ends = admin.listOffsets(partitions).all().get().entrySet().stream()
                        .collect(Collectors.toMap(
                                Map.Entry::getKey,
                                end -> new OffsetAndMetadata(end.getValue().offset())));
                admin.alterConsumerGroupOffsets(group, ends).all().get();
            }
        } catch (InterruptedException | ExecutionException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Not a port that the operating system suggests. It also gives those to outgoing connections, and then the port is
     * taken before our service starts, or while it is dead.
     */
    private static int freePort() {
        while (true) {
            int port = NEXT_PORT.getAndIncrement();
            try (ServerSocket _ = new ServerSocket(port)) {
                return port;
            } catch (IOException e) {
                // Somebody else uses it.
            }
        }
    }

    @Override
    public void close() {
        toClose.forEach(Runnable::run);
        databases.forEach(Infrastructure::dropDatabase);
        http.shutdownNow();
    }
}

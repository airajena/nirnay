package io.github.airajena.nirnay.system;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** One running copy of a service, as a program of its own. It can be killed at any moment and started again. */
final class Copy implements AutoCloseable {

    /** Small, because five of these run at the same time, and quick to start. */
    static final List<String> SMALL = List.of("-Xmx160m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1");

    /** With everything that makes Java fast after a while. */
    static final List<String> FAST = List.of("-Xmx512m");

    private final String name;
    private final int healthPort;
    private final HttpClient http;
    private final ProcessBuilder program;
    private final Thread emergencyStop = new Thread(this::stop);
    private @Nullable Process process;

    /**
     * @param service the name of the module without its prefix
     * @param jvm options of Java itself
     * @param settings environment variables, as in production
     * @param options settings that only a test changes, such as shorter times
     */
    Copy(
            String service,
            String name,
            int healthPort,
            List<String> jvm,
            Map<String, String> settings,
            List<String> options,
            Path logs,
            HttpClient http) {
        this.name = name;
        this.healthPort = healthPort;
        this.http = http;
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(jvm);
        command.add("-Duser.timezone=UTC");
        command.add("-jar");
        command.add(System.getProperty("nirnay.jar." + service));
        command.addAll(options);
        program = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(
                        logs.resolve(name + ".log").toFile()));
        program.environment().putAll(settings);
        Runtime.getRuntime().addShutdownHook(emergencyStop);
    }

    synchronized void start() {
        try {
            Process started = program.start();
            process = started;
            var _ = started.onExit().thenRun(() -> restart(started));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A service that cannot reach its database while it starts gives up. Docker starts it again, and so do we. */
    private synchronized void restart(Process ended) {
        if (ended.equals(process)) {
            start();
        }
    }

    /** Without any chance to finish something, like a power cut. */
    void kill() {
        stop();
    }

    private synchronized void stop() {
        Process running = process;
        if (running != null) {
            // First, so that nobody starts it again.
            process = null;
            running.destroyForcibly();
            running.onExit().join();
        }
    }

    /** Whether it answers, and reaches its database. */
    boolean isHealthy() {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + healthPort + "/actuator/health"))
                    .timeout(Duration.ofSeconds(2))
                    .build();
            return http.send(request, BodyHandlers.discarding()).statusCode() == 200;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** Everything the service measures, in the text format of Prometheus. */
    String metrics() {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + healthPort + "/actuator/prometheus"))
                    .build();
            return http.send(request, BodyHandlers.ofString()).body();
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** Health and metrics. */
    int healthPort() {
        return healthPort;
    }

    @Override
    public String toString() {
        return name;
    }

    @Override
    public void close() {
        stop();
        Runtime.getRuntime().removeShutdownHook(emergencyStop);
    }
}

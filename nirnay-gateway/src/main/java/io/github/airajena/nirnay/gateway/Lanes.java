package io.github.airajena.nirnay.gateway;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** Two lanes for every bank: one sends, one asks. */
@Component
class Lanes implements SmartLifecycle {

    private final GatewaySettings settings;
    private final Sender sender;
    private final Checker checker;
    private final List<Lane<?>> lanes = new ArrayList<>();

    Lanes(GatewaySettings settings, Sender sender, Checker checker) {
        this.settings = settings;
        this.sender = sender;
        this.checker = checker;
    }

    @Override
    public synchronized void start() {
        for (String bank : settings.callbackSecrets().keySet()) {
            int size = settings.callsPerBank();
            lanes.add(new Lane<>("send-" + bank, size, () -> sender.claim(bank), sender::send));
            lanes.add(new Lane<>("check-" + bank, size, () -> checker.claim(bank), checker::ask));
        }
        lanes.forEach(Lane::start);
    }

    @Override
    public synchronized void stop() {
        Duration patience = settings.callTimeout().plusSeconds(1);
        try (var stoppers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Lane<?> lane : lanes) {
                stoppers.execute(() -> {
                    try {
                        lane.stop(patience);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
        }
        lanes.clear();
    }

    @Override
    public synchronized boolean isRunning() {
        return !lanes.isEmpty();
    }
}

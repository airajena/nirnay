package io.github.airajena.nirnay.gateway;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Works on the tasks of one kind for one bank, with a limited number of open calls. A bank that hangs fills its own
 * lanes and nobody else's (NFR-6).
 */
final class Lane<T> {

    private static final Logger LOG = LoggerFactory.getLogger(Lane.class);
    private static final Duration PAUSE = Duration.ofMillis(100);
    private static final Duration PAUSE_AFTER_ERROR = Duration.ofSeconds(1);

    private final String name;
    private final int size;
    private final Semaphore free;
    private final Supplier<Optional<T>> claim;
    private final Consumer<T> work;
    private final Thread loop;
    private final ExecutorService calls;
    private volatile boolean stopping;

    /**
     * @param claim takes one task, or none if there is nothing to do
     * @param work may take long
     */
    Lane(String name, int size, Supplier<Optional<T>> claim, Consumer<T> work) {
        this.name = name;
        this.size = size;
        this.free = new Semaphore(size);
        this.claim = claim;
        this.work = work;
        // Platform threads, because virtual ones can block each other for ever (ADR-015). The size limits their number.
        this.calls = Executors.newCachedThreadPool(
                Thread.ofPlatform().name(name + "-call-", 0).daemon().factory());
        this.loop = Thread.ofPlatform().name(name).daemon().unstarted(this::run);
    }

    void start() {
        loop.start();
    }

    /** Takes no new tasks and waits for the open calls. */
    void stop(Duration patience) throws InterruptedException {
        stopping = true;
        loop.join(patience);
        if (!free.tryAcquire(size, patience.toMillis(), TimeUnit.MILLISECONDS)) {
            LOG.warn("{}: stopped with open calls. Their results will be found by status checks or files", name);
        }
        calls.shutdown();
    }

    private void run() {
        try {
            while (!stopping) {
                // First a free place, then a task. A claimed task must not wait, because its time is running.
                if (free.tryAcquire(PAUSE.toMillis(), TimeUnit.MILLISECONDS)) {
                    startNext();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void startNext() throws InterruptedException {
        Optional<T> task;
        try {
            task = claim.get();
        } catch (RuntimeException e) {
            free.release();
            LOG.warn("{}: cannot take a task, trying again: {}", name, e.toString());
            Thread.sleep(PAUSE_AFTER_ERROR);
            return;
        }
        if (task.isEmpty()) {
            free.release();
            Thread.sleep(PAUSE);
            return;
        }
        calls.execute(() -> {
            try {
                work.accept(task.get());
            } catch (RuntimeException e) {
                // The attempt stays open. Status checks and files will tell.
                LOG.error("{}: a call failed", name, e);
            } finally {
                free.release();
            }
        });
    }
}

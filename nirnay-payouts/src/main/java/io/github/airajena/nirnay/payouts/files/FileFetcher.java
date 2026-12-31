package io.github.airajena.nirnay.payouts.files;

import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.PayoutRules;
import io.github.airajena.nirnay.payouts.files.BankFileStore.FileId;
import io.github.airajena.nirnay.payouts.files.FileMetrics.Rejection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Gets every file of every day since the first payout, however long we or the bank were away. */
@Component
class FileFetcher implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(FileFetcher.class);

    private final BankFileStore store;
    private final FileClient client;
    private final FileLoader loader;
    private final FileSettings settings;
    private final PayoutRules rules;
    private final FileMetrics metrics;
    private final Clock clock;
    private final ExecutorService threads = Executors.newCachedThreadPool(
            Thread.ofPlatform().name("bank-files-", 0).daemon().factory());
    private final Set<String> busy = ConcurrentHashMap.newKeySet();

    FileFetcher(
            BankFileStore store,
            FileClient client,
            FileLoader loader,
            FileSettings settings,
            PayoutRules rules,
            FileMetrics metrics,
            Clock clock) {
        this.store = store;
        this.client = client;
        this.loader = loader;
        this.settings = settings;
        this.rules = rules;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * Starts a round for every bank whose last round has ended. A download may take minutes, and a bank that hangs must
     * not keep us from the files of the others.
     *
     * @return one for each bank that was started
     */
    @Scheduled(fixedDelayString = "${nirnay.files.fetch-every}")
    List<Future<?>> startFetching() {
        Instant now = Times.now(clock);
        LocalDate newest = LocalDate.ofInstant(now, rules.bankZone()).minusDays(settings.newestAgeDays());
        var files = store.toFetch(newest, now.minus(settings.checkAgainEvery()), now.minus(settings.checkAgainFor()));
        List<Future<?>> started = new ArrayList<>();
        files.stream().collect(Collectors.groupingBy(FileId::bankCode)).forEach((bank, itsFiles) -> {
            if (busy.add(bank)) {
                started.add(threads.submit(() -> {
                    try {
                        fetchAll(itsFiles);
                    } finally {
                        busy.remove(bank);
                    }
                }));
            }
        });
        return started;
    }

    private void fetchAll(List<FileId> files) {
        for (FileId file : files) {
            try {
                fetch(file);
            } catch (IOException e) {
                LOG.warn("cannot get the file of {} for {}: {}", file.bankCode(), file.date(), e.toString());
            } catch (InterruptedException e) {
                // We are shutting down.
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                LOG.error("the file of {} for {} is not loaded, trying again later", file.bankCode(), file.date(), e);
            }
        }
    }

    @Override
    public void close() {
        threads.shutdownNow();
    }

    private void fetch(FileId file) throws IOException, InterruptedException {
        // A counter that first appears with 1 looks as if it had never grown.
        for (Rejection reason : Rejection.values()) {
            var _ = metrics.rejected(file.bankCode(), reason);
        }
        Path content = Files.createTempFile("bank-file-", ".txt");
        try {
            if (!client.download(file, content)) {
                return;
            }
            switch (loader.load(file, content)) {
                case LOADED -> LOG.info("loaded the file of {} for {}", file.bankCode(), file.date());
                case SAME_AGAIN -> {}
                case DIFFERENT -> {
                    LOG.error(
                            "{} offers another file for {} than the one we loaded. It is not used",
                            file.bankCode(),
                            file.date());
                    metrics.rejected(file.bankCode(), Rejection.DIFFERENT).increment();
                }
            }
        } catch (BadFileException e) {
            LOG.error("rejected the file of {} for {}: {}", file.bankCode(), file.date(), e.getMessage());
            metrics.rejected(file.bankCode(), Rejection.BROKEN).increment();
        } finally {
            Files.deleteIfExists(content);
        }
    }
}

package io.github.airajena.nirnay.payouts.files;

import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.PayoutRules;
import io.github.airajena.nirnay.payouts.files.BankFileStore.FileId;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Gets every file of every day since the first payout, however long we or the bank were away. */
@Component
class FileFetcher {

    private static final Logger LOG = LoggerFactory.getLogger(FileFetcher.class);

    private final BankFileStore store;
    private final FileClient client;
    private final FileLoader loader;
    private final FileSettings settings;
    private final PayoutRules rules;
    private final MeterRegistry metrics;
    private final Clock clock;

    FileFetcher(
            BankFileStore store,
            FileClient client,
            FileLoader loader,
            FileSettings settings,
            PayoutRules rules,
            MeterRegistry metrics,
            Clock clock) {
        this.store = store;
        this.client = client;
        this.loader = loader;
        this.settings = settings;
        this.rules = rules;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${nirnay.files.fetch-every}")
    void fetchAll() throws InterruptedException {
        Instant now = Times.now(clock);
        LocalDate newest = LocalDate.ofInstant(now, rules.bankZone()).minusDays(settings.newestAgeDays());
        var files = store.toFetch(newest, now.minus(settings.checkAgainEvery()), now.minus(settings.checkAgainFor()));
        for (FileId file : files) {
            try {
                fetch(file);
            } catch (IOException e) {
                // One bank in trouble must not keep us from the files of the others.
                LOG.warn("cannot get the file of {} for {}: {}", file.bankCode(), file.date(), e.toString());
            }
        }
    }

    private void fetch(FileId file) throws IOException, InterruptedException {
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
                    countRejected(file, "different");
                }
            }
        } catch (BadFileException e) {
            LOG.error("rejected the file of {} for {}: {}", file.bankCode(), file.date(), e.getMessage());
            countRejected(file, "broken");
        } finally {
            Files.deleteIfExists(content);
        }
    }

    private void countRejected(FileId file, String reason) {
        metrics.counter("nirnay.files.rejected", "bank", file.bankCode(), "reason", reason)
                .increment();
    }
}

package io.github.airajena.nirnay.payouts.files;

import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.FactKind;
import io.github.airajena.nirnay.payouts.FactService;
import io.github.airajena.nirnay.payouts.ReviewService;
import io.github.airajena.nirnay.payouts.StoredFact;
import io.github.airajena.nirnay.payouts.files.BankFileStore.LoadedRow;
import io.github.airajena.nirnay.payouts.files.BankFileStore.RowKey;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Draws conclusions from loaded files. Every step is small, runs in a transaction of its own and remembers that it was
 * done, so after a crash the rest continues.
 */
@Component
class FileApplier {

    private static final Logger LOG = LoggerFactory.getLogger(FileApplier.class);
    private static final int BATCH = 500;

    private final TransactionTemplate transaction;
    private final BankFileStore store;
    private final FactService facts;
    private final ReviewService reviews;
    private final Clock clock;

    FileApplier(
            TransactionTemplate transaction,
            BankFileStore store,
            FactService facts,
            ReviewService reviews,
            Clock clock) {
        this.transaction = transaction;
        this.store = store;
        this.facts = facts;
        this.reviews = reviews;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${nirnay.files.apply-every}")
    void applyRows() {
        List<RowKey> rows = store.findUnapplied(RowKey.FIRST, BATCH);
        while (!rows.isEmpty()) {
            rows.forEach(row ->
                    inTransaction("row " + row, () -> store.lockUnapplied(row).ifPresent(this::apply)));
            rows = store.findUnapplied(rows.getLast(), BATCH);
        }
    }

    private void apply(LoadedRow row) {
        Instant now = Times.now(clock);
        row.attemptId()
                .ifPresentOrElse(
                        attempt -> {
                            FactKind kind = row.debit() ? FactKind.SETTLED : FactKind.RETURNED;
                            facts.learn(StoredFact.fileRow(
                                    attempt, kind, row.amount(), row.key().id(), now));
                            store.markProvenByFile(attempt, now);
                        },
                        () -> reviews.takeUnexplainedRow(
                                row.key().bankCode(),
                                row.key().id(),
                                row.debit() ? row.amount().negated() : row.amount(),
                                now));
        store.markApplied(row.key(), now);
    }

    /** An attempt that is in no file was not paid, but only if we have all files that could list it. */
    @Scheduled(fixedDelayString = "${nirnay.files.apply-every}")
    void findAbsent() {
        // What fails or does not fit into one batch is found again next time.
        for (UUID attempt : store.findAbsent(BATCH)) {
            inTransaction("absence of attempt " + attempt, () -> {
                Instant now = Times.now(clock);
                facts.learn(StoredFact.message(attempt, FactKind.ABSENT, StoredFact.Source.FILE, "absent", now));
                store.markProvenByFile(attempt, now);
            });
        }
    }

    /** A mistake of ours in one payout must not stop the whole file. */
    private void inTransaction(String what, Runnable step) {
        try {
            transaction.executeWithoutResult(_ -> step.run());
        } catch (DataAccessException | TransactionException e) {
            throw e;
        } catch (RuntimeException e) {
            LOG.error("cannot apply {}, trying again later", what, e);
        }
    }
}

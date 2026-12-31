package io.github.airajena.nirnay.payouts.files;

import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.files.BankFileReader.Row;
import io.github.airajena.nirnay.payouts.files.BankFileReader.Totals;
import io.github.airajena.nirnay.payouts.files.BankFileStore.FileId;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Brings a downloaded file into the database, completely or not at all (FR-30, FR-33). */
@Component
class FileLoader {

    enum Outcome {
        LOADED,
        /** We have this file already. */
        SAME_AGAIN,
        /** We have another file for this day. Only a person can decide which one is right. */
        DIFFERENT
    }

    private static final int BATCH = 1_000;

    private final TransactionTemplate transaction;
    private final BankFileStore store;
    private final Clock clock;

    FileLoader(TransactionTemplate transaction, BankFileStore store, Clock clock) {
        this.transaction = transaction;
        this.store = store;
        this.clock = clock;
    }

    /** @throws BadFileException if the file cannot be trusted. Then nothing is stored */
    Outcome load(FileId file, Path content) throws IOException, BadFileException {
        MessageDigest sha256 = sha256();
        Totals totals;
        // First to the end without the database. Most mistakes show only in the last line.
        try (InputStream in = new DigestInputStream(open(content), sha256)) {
            totals = BankFileReader.read(in, file.bankCode(), file.date(), _ -> {});
        }
        byte[] hash = sha256.digest();
        return Objects.requireNonNull(transaction.execute(_ -> {
            Instant now = Times.now(clock);
            if (store.insertIfNew(file, hash, totals, now)) {
                insertRows(file, content);
                return Outcome.LOADED;
            }
            store.markChecked(file, now);
            byte[] known = store.hashOf(file).orElseThrow();
            return MessageDigest.isEqual(known, hash) ? Outcome.SAME_AGAIN : Outcome.DIFFERENT;
        }));
    }

    private void insertRows(FileId file, Path content) {
        List<Row> batch = new ArrayList<>(BATCH);
        try (InputStream in = open(content)) {
            BankFileReader.read(in, file.bankCode(), file.date(), row -> {
                batch.add(row);
                if (batch.size() == BATCH) {
                    store.insertRows(file, batch);
                    batch.clear();
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (BadFileException e) {
            throw new IllegalStateException("the file changed while we were reading it", e);
        }
        if (!batch.isEmpty()) {
            store.insertRows(file, batch);
        }
    }

    private static InputStream open(Path content) throws IOException {
        return new BufferedInputStream(Files.newInputStream(content));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK has SHA-256", e);
        }
    }
}

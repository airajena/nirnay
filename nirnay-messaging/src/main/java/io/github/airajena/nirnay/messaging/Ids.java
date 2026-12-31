package io.github.airajena.nirnay.messaging;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.UUID;

/** UUIDs of version 7. They grow with time, so new rows land at the end of an index and not all over it. */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Ids() {}

    public static UUID next(Instant now) {
        long version = 0x7000 | RANDOM.nextInt(0x1000);
        long variant = 0x8000_0000_0000_0000L | RANDOM.nextLong() >>> 2;
        return new UUID(now.toEpochMilli() << 16 | version, variant);
    }
}

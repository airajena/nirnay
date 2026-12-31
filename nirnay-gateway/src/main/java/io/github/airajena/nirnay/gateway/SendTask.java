package io.github.airajena.nirnay.gateway;

import java.time.Instant;
import java.util.UUID;

/** One attempt that is about to be sent. */
record SendTask(
        UUID attemptId,
        String bankCode,
        String bankReference,
        long amountPaise,
        String beneficiaryToken,
        Instant sendBefore) {}

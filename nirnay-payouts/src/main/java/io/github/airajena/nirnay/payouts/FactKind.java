package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Fact;
import io.github.airajena.nirnay.core.Fact.Signal;
import org.jspecify.annotations.Nullable;

/** What a row of the table {@code fact} says. Some rows are only history: they prove nothing. */
public enum FactKind {
    NOT_SENT(Signal.NOT_SENT, "not paid, the request never left us"),
    SUCCESS(Signal.SUCCESS, "paid, unless a file says otherwise"),
    DECLINED(Signal.DECLINED, "not paid"),
    REFUSED(Signal.REFUSED, "not paid, and another attempt cannot work"),
    NOT_FOUND_FINAL(Signal.NOT_FOUND_FINAL, "not paid, the request can no longer arrive"),
    ABSENT(Signal.ABSENT, "not paid, it is in no file that could list it"),
    CONFIRMED_NOT_PAID(Signal.CONFIRMED_NOT_PAID, "not paid, the bank confirmed it to a person"),
    /** A row of a file. It has an amount. */
    SETTLED(null, "paid"),
    /** A row of a file. It has an amount. */
    RETURNED(null, "the money came back"),
    TIMEOUT(null, "nothing"),
    PENDING(null, "nothing"),
    NOT_FOUND(null, "nothing, the request could still arrive");

    private final @Nullable Signal signal;
    private final String proves;

    FactKind(@Nullable Signal signal, String proves) {
        this.signal = signal;
        this.proves = proves;
    }

    /** For people. */
    public String proves() {
        return proves;
    }

    boolean isHistoryOnly() {
        return this == TIMEOUT || this == PENDING || this == NOT_FOUND;
    }

    /** The fact without an amount that this kind stands for, or null. */
    @Nullable
    Fact signal() {
        return signal;
    }
}

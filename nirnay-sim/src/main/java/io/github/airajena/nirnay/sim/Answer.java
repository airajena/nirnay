package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Fact.Signal;

/** What a bank says about a request. It is not always true. */
enum Answer {
    PAID(Signal.SUCCESS),
    DECLINED(Signal.DECLINED),
    REFUSED(Signal.REFUSED);

    private final Signal signal;

    Answer(Signal signal) {
        this.signal = signal;
    }

    Signal asFact() {
        return signal;
    }
}

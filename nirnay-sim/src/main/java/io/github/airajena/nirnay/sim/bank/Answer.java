package io.github.airajena.nirnay.sim.bank;

import io.github.airajena.nirnay.core.Fact.Signal;

/** What a bank says about a request. It is not always true. */
public enum Answer {
    PAID(Signal.SUCCESS),
    DECLINED(Signal.DECLINED),
    REFUSED(Signal.REFUSED);

    private final Signal signal;

    Answer(Signal signal) {
        this.signal = signal;
    }

    public Signal asFact() {
        return signal;
    }
}

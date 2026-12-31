package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;

/** On silence, it sends a new attempt. */
final class Retry extends SimpleDesign {

    Retry(int payout, Money amount, World world) {
        super(payout, amount, world);
    }

    @Override
    protected void onSilence(Reference reference) {
        if (canTryAgain()) {
            createAttempt();
        }
    }
}

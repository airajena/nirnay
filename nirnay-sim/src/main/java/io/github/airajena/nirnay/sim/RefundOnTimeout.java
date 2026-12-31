package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;

/** On silence, it gives the money back at once. */
final class RefundOnTimeout extends SimpleDesign {

    RefundOnTimeout(int payout, Money amount, World world) {
        super(payout, amount, world);
    }

    @Override
    protected void onSilence(Reference reference) {
        refundInDoubt();
    }
}

package io.github.airajena.nirnay.payouts;

/** The customer does not have the money. The whole transaction has to be rolled back. */
public final class InsufficientBalanceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    InsufficientBalanceException() {
        super("the available balance is too low");
    }
}

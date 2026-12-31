package io.github.airajena.nirnay.payouts.files;

/** A file that cannot be trusted. Nothing of it is used. */
final class BadFileException extends Exception {

    private static final long serialVersionUID = 1L;

    BadFileException(String reason) {
        super(reason);
    }
}

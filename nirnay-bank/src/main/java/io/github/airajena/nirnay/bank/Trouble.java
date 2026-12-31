package io.github.airajena.nirnay.bank;

/** The ways in which a bank can fail to answer. Nothing can be concluded from any of them. */
enum Trouble {
    /** "We are still working on it", whether or not that is true. */
    PENDING,
    SERVER_ERROR,
    /** The answer ends in the middle. */
    BROKEN_BODY,
    /** The connection stays open, and nothing comes. */
    HANG
}

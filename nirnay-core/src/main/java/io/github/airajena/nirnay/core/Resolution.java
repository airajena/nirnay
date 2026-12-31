package io.github.airajena.nirnay.core;

import java.util.Set;

/**
 * The result of evaluating a payout.
 *
 * @param provisional whether the outcome is not settled yet. A settled payment can still be returned later
 * @param books what the books should say
 * @param reviewReasons why a person is needed. Empty if nobody is
 */
public record Resolution(
        Status status, boolean provisional, Books books, NextAction nextAction, Set<ReviewReason> reviewReasons) {}

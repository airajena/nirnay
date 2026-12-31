package io.github.airajena.nirnay.core;

/**
 * The rule that decided a verdict. The order of the constants is their priority: the first one that matches wins (see
 * {@link Attempt#ruling()} and design §4).
 */
public enum Ruling {
    FILE_SHOWS_RETURN(Verdict.RETURNED, "The bank's file lists the payment as returned."),
    FILE_SHOWS_PAYMENT(Verdict.PAID, "The bank's file lists the payment."),
    BANK_CONFIRMED_NOT_PAID(Verdict.NOT_PAID, "The bank confirmed to a person that it did not pay."),
    EVIDENCE_CONFLICTS(Verdict.CONFLICT, "The bank reported a success, but there is proof against it."),
    BANK_REPORTED_SUCCESS(Verdict.PAID, "The bank reported a success. Its file has not confirmed it yet."),
    PROVEN_NOT_PAID(Verdict.NOT_PAID, "There is proof that the bank did not pay."),
    NO_PROOF(Verdict.UNKNOWN, "Nothing proves whether the bank paid.");

    private final Verdict verdict;
    private final String explanation;

    Ruling(Verdict verdict, String explanation) {
        this.verdict = verdict;
        this.explanation = explanation;
    }

    public Verdict verdict() {
        return verdict;
    }

    /** One sentence for the people who read the explanation of a payout. */
    public String explanation() {
        return explanation;
    }
}

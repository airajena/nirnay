package io.github.airajena.nirnay.messaging;

/** The Kafka topics (docs/05 §1). */
public final class Topics {

    /** From payouts to the gateway. */
    public static final String BANK_COMMANDS = "nirnay.bank-commands";

    /** From the gateway to payouts. */
    public static final String BANK_FACTS = "nirnay.bank-facts";

    private Topics() {}

    /** Where messages go that nobody can read. */
    public static String dead(String topic) {
        return topic + ".dead";
    }
}

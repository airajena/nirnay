package io.github.airajena.nirnay.sim;

/** Our unique name for one attempt of one payout. */
record Reference(int payout, int attempt) {

    @Override
    public String toString() {
        return "payout " + payout + ", attempt " + attempt;
    }
}

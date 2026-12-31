package io.github.airajena.nirnay.payouts.api;

/** Who sent a request, according to the API key. */
record Caller(String name, Role role) {

    static final String ATTRIBUTE = "nirnay.caller";

    enum Role {
        CLIENT,
        OPERATOR
    }

    boolean isOperator() {
        return role == Role.OPERATOR;
    }

    void mustBe(Role required) {
        if (role != required) {
            throw new ApiException(ErrorCode.FORBIDDEN, "This needs a key with the role " + required + ".");
        }
    }
}

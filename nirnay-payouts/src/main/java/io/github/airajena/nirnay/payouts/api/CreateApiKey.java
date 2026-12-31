package io.github.airajena.nirnay.payouts.api;

import java.util.HexFormat;

/** Prints a new API key once, and the statement that stores its hash. */
final class CreateApiKey {

    private CreateApiKey() {}

    public static void main(String... args) {
        if (args.length != 2 || !args[0].matches("[A-Za-z0-9._-]{1,50}")) {
            throw new IllegalArgumentException("usage: <owner> CLIENT|OPERATOR");
        }
        Caller.Role role = Caller.Role.valueOf(args[1]);
        String key = ApiKeys.newKey();
        System.out.println("Key, shown only now: " + key);
        System.out.printf(
                "INSERT INTO api_key (key_sha256, owner, role) VALUES ('\\x%s', '%s', '%s');%n",
                HexFormat.of().formatHex(ApiKeys.hash(key)), args[0], role);
    }
}

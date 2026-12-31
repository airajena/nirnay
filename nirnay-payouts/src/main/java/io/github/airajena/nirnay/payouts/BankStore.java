package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.BankProfile;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The table {@code bank_profile}. A change is a new version, and an attempt keeps the one it started with. */
@Repository
class BankStore {

    record VersionedProfile(int version, BankProfile profile) {}

    private static final String SELECT = """
            SELECT version, honours_expiry,
                   extract(epoch FROM send_valid_for)::BIGINT   AS send_valid_for,
                   extract(epoch FROM not_found_margin)::BIGINT AS not_found_margin,
                   extract(epoch FROM max_wander)::BIGINT       AS max_wander
              FROM bank_profile JOIN bank_risk USING (bank_code)
            """;

    private final JdbcClient jdbc;

    BankStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The newest version. Empty if we do not work with this bank. */
    Optional<VersionedProfile> currentProfile(String bankCode) {
        return jdbc.sql(SELECT + " WHERE bank_code = :bank ORDER BY version DESC LIMIT 1")
                .param("bank", bankCode)
                .query(BankStore::profile)
                .optional();
    }

    /** The profile that an attempt was created with. */
    BankProfile profile(String bankCode, int version) {
        return jdbc.sql(SELECT + " WHERE bank_code = :bank AND version = :version")
                .param("bank", bankCode)
                .param("version", version)
                .query(BankStore::profile)
                .single()
                .profile();
    }

    private static VersionedProfile profile(ResultSet row, int number) throws SQLException {
        return new VersionedProfile(
                row.getInt("version"),
                new BankProfile(
                        row.getBoolean("honours_expiry"),
                        Duration.ofSeconds(row.getLong("send_valid_for")),
                        Duration.ofSeconds(row.getLong("not_found_margin")),
                        Duration.ofSeconds(row.getLong("max_wander"))));
    }
}

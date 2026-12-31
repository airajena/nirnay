package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Nobody can rewrite history through the service, not even with a bug or an injection (docs/12). */
class DatabaseRightsTest extends ServiceTest {

    @Autowired
    private JdbcClient asService;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE fact SET kind = 'SUCCESS'",
                "DELETE FROM fact",
                "UPDATE decision SET amount_paise = 1",
                "DELETE FROM decision",
                "UPDATE ledger_entry SET delta_paise = 1",
                "DELETE FROM ledger_entry",
                "TRUNCATE ledger_entry",
                "DELETE FROM payout",
                "UPDATE payout SET amount_paise = 1",
                "UPDATE bank_risk SET limit_paise = 999999999",
                "UPDATE bank_profile SET honours_expiry = TRUE",
                "UPDATE bank_file_row SET amount_paise = 1",
                "DELETE FROM bank_file_row",
                "UPDATE bank_file SET sha256 = '\\x00'",
                "DELETE FROM bank_file",
                "UPDATE review_case SET opened_at = now()",
                "DELETE FROM review_case",
                "UPDATE case_resolution SET resolved_by = 'somebody else'",
                "INSERT INTO api_key VALUES ('\\x00', 'me', 'OPERATOR')",
                "CREATE TABLE mine (id INT)"
            })
    void theServiceMayNot(String statement) {
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> asService.sql(statement).update())
                .withStackTraceContaining("permission denied");
    }
}

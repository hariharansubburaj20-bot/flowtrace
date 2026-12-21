package io.flowtrace.common.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SqlSanitizerTest {

    static Stream<Arguments> sanitizerParityCases() {
        return Stream.of(
                Arguments.of(
                        "SELECT * FROM users WHERE email = 'alice@example.com' AND age >= 21 AND balance = -42.50",
                        "SELECT * FROM users WHERE email = ? AND age >= ? AND balance = ?"
                ),
                Arguments.of(
                        "INSERT INTO notes (author, body) VALUES ('O''Reilly', 'It\\'s a \\'test\\' with 123')",
                        "INSERT INTO notes (author, body) VALUES (?, ?)"
                ),
                Arguments.of(
                        "SELECT \"user_2\", col1 FROM \"audit_logs_v2\" WHERE user_2 = 'abc' AND score = 1e5 AND delta = 2.5E-3",
                        "SELECT \"user_2\", col1 FROM \"audit_logs_v2\" WHERE user_2 = ? AND score = ? AND delta = ?"
                ),
                Arguments.of(
                        "SELECT \"quoted\"\"col\" FROM \"t1\" WHERE \"quoted\"\"col\" = 'secret_val'",
                        "SELECT \"quoted\"\"col\" FROM \"t1\" WHERE \"quoted\"\"col\" = ?"
                ),
                Arguments.of(
                        "/* fetch active */ SELECT id FROM accounts -- filter tenant\n WHERE tenant_id = 99 /* end */",
                        "SELECT id FROM accounts WHERE tenant_id = ?"
                ),
                Arguments.of(
                        "SELECT * FROM orders WHERE id IN (101, 102, 103) AND status in ('NEW', 'PENDING')",
                        "SELECT * FROM orders WHERE id IN (?) AND status IN (?)"
                ),
                Arguments.of(
                        "UPDATE accounts SET balance = balance - 100, retry_count = 0 WHERE account_id IN ('acc-1', 'acc-2') -- debit",
                        "UPDATE accounts SET balance = balance - ?, retry_count = ? WHERE account_id IN (?)"
                ),
                Arguments.of(
                        "SELECT .5, -.5, +.5, (1)-2, (1)-.5 FROM accounts WHERE id = $1 AND org_id = $2 AND secret = $$secret$$ AND note = $tag$hello 'world'$tag$ AND tag = 'foo$$bar'",
                        "SELECT ?, ?, ?, (?)-?, (?)-? FROM accounts WHERE id = $1 AND org_id = $2 AND secret = ? AND note = ? AND tag = ?"
                ),
                Arguments.of(
                        "SELECT foo$$bar FROM pg_catalog",
                        "SELECT foo$$bar FROM pg_catalog"
                )
        );
    }

    @ParameterizedTest
    @MethodSource("sanitizerParityCases")
    void shouldSanitizeSqlWithParityToSdkSqlParameterMasker(String rawSql, String expectedSanitized) {
        assertEquals(expectedSanitized, SqlSanitizer.sanitize(rawSql));
    }

    @Test
    void shouldHandleNullAndBlankInputs() {
        assertNull(SqlSanitizer.sanitize(null));
        assertEquals("", SqlSanitizer.sanitize(""));
        assertEquals("", SqlSanitizer.sanitize("   \n\t "));
    }
}

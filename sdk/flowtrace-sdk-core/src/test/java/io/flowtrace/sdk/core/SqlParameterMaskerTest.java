package io.flowtrace.sdk.core;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SqlParameterMaskerTest {

    @Test
    void shouldMaskStringAndNumericLiterals() {
        String sql = "SELECT * FROM users WHERE email = 'alice@example.com' AND age >= 21 AND balance = -42.50";
        assertEquals(
                "SELECT * FROM users WHERE email = ? AND age >= ? AND balance = ?",
                SqlParameterMasker.sanitize(sql)
        );
    }

    @Test
    void shouldHandleEscapedSingleQuotesWithoutBreakingTokens() {
        String sql = "INSERT INTO notes (author, body) VALUES ('O''Reilly', 'It\\'s a \\'test\\' with 123')";
        assertEquals(
                "INSERT INTO notes (author, body) VALUES (?, ?)",
                SqlParameterMasker.sanitize(sql)
        );
    }

    @Test
    void shouldPreserveDoubleQuotedIdentifiersAndIdentifiersWithDigits() {
        String sql = "SELECT \"user_2\", col1 FROM \"audit_logs_v2\" WHERE user_2 = 'abc' AND score = 1e5";
        assertEquals(
                "SELECT \"user_2\", col1 FROM \"audit_logs_v2\" WHERE user_2 = ? AND score = ?",
                SqlParameterMasker.sanitize(sql)
        );
    }

    @Test
    void shouldStripSingleLineAndBlockCommentsSafely() {
        String sql = "/* fetch active */ SELECT id FROM accounts -- filter tenant\n WHERE tenant_id = 99 /* end */";
        assertEquals(
                "SELECT id FROM accounts WHERE tenant_id = ?",
                SqlParameterMasker.sanitize(sql)
        );
    }

    @Test
    void shouldNormalizeInLists() {
        String sql = "SELECT * FROM orders WHERE id IN (101, 102, 103) AND status in ('NEW', 'PENDING')";
        assertEquals(
                "SELECT * FROM orders WHERE id IN (?) AND status IN (?)",
                SqlParameterMasker.sanitize(sql)
        );
    }

    @Test
    void shouldHandleNullAndBlankInputs() {
        assertNull(SqlParameterMasker.sanitize(null));
        assertEquals("", SqlParameterMasker.sanitize("   \n\t "));
    }

    @Test
    void shouldOmitBindParametersByDefaultAndMaskWhenEnabled() {
        SensitiveDataMasker masker = new SensitiveDataMasker(Set.of("iban"));
        Map<String, Object> namedParams = Map.of(
                "password", "hunter2",
                "iban", "DE89370400440532013000",
                "userId", 42,
                "authHeader", "Bearer secret-jwt-token"
        );

        assertTrue(SqlParameterMasker.maskBindParameters(namedParams, false, masker).isEmpty());

        Map<String, String> masked = SqlParameterMasker.maskBindParameters(namedParams, true, masker);
        assertEquals(SensitiveDataMasker.MASK, masked.get("password"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("iban"));
        assertEquals("42", masked.get("userId"));
        assertEquals("Bearer [MASKED]", masked.get("authHeader"));
    }

    @Test
    void shouldMaskSensitiveIndexedJdbcParametersWhenEnabled() {
        String sql = "INSERT INTO users (username, password) VALUES (?, ?)";
        Map<Integer, Object> params = Map.of(1, "alice", 2, "s3cr3t");

        assertTrue(SqlParameterMasker.maskIndexedParameters(sql, params, false, null).isEmpty());

        Map<String, String> masked = SqlParameterMasker.maskIndexedParameters(sql, params, true, null);
        assertEquals("alice", masked.get("db.statement.param.1"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("db.statement.param.2"));
    }

    @Test
    void shouldExtractSqlOperationAndTable() {
        assertEquals("SELECT", SqlParameterMasker.extractOperation("/* c */ select * from users"));
        assertEquals("users", SqlParameterMasker.extractTable("SELECT * FROM \"users\" WHERE id = 1"));
        assertEquals("orders", SqlParameterMasker.extractTable("INSERT INTO orders (id) VALUES (1)"));
        assertEquals("accounts", SqlParameterMasker.extractTable("UPDATE accounts SET balance = 0 WHERE id = 1"));
        assertEquals("sessions", SqlParameterMasker.extractTable("DELETE FROM sessions WHERE expired = 1"));
    }

    @Test
    void shouldNotShiftIndexedParameterInferenceWhenPrecededByLiterals() {
        String insertSql = "INSERT INTO users (username, password) VALUES ('alice', ?)";
        Map<String, String> insertMasked = SqlParameterMasker.maskIndexedParameters(
                insertSql, Map.of(1, "hunter2_secret"), true, null);
        assertEquals(SensitiveDataMasker.MASK, insertMasked.get("db.statement.param.1"));

        String whereSql = "SELECT id FROM users WHERE tenant_id = 42 AND password = ?";
        Map<String, String> whereMasked = SqlParameterMasker.maskIndexedParameters(
                whereSql, Map.of(1, "hunter2_secret"), true, null);
        assertEquals(SensitiveDataMasker.MASK, whereMasked.get("db.statement.param.1"));

        String literalQuestionSql = "SELECT id FROM users WHERE note = 'why?' AND token = ? /* ? */";
        Map<String, String> qMasked = SqlParameterMasker.maskIndexedParameters(
                literalQuestionSql, Map.of(1, "tok_secret_value"), true, null);
        assertEquals(SensitiveDataMasker.MASK, qMasked.get("db.statement.param.1"));
    }

    @Test
    void shouldMaskPostgresDollarQuotedStringsAndLeadingDotDecimals() {
        String sql = "SELECT .5, -.5, +.5 FROM accounts WHERE secret = $$secret$$ AND note = $tag$secret$tag$ AND param = $1 AND other = $2";
        assertEquals(
                "SELECT ?, ?, ? FROM accounts WHERE secret = ? AND note = ? AND param = $1 AND other = $2",
                SqlParameterMasker.sanitize(sql)
        );
        assertEquals(
                "SELECT (?)-?, (?)-? FROM calc",
                SqlParameterMasker.sanitize("SELECT (1)-2, (1)-.5 FROM calc")
        );
        assertEquals(
                "SELECT foo$$bar FROM t",
                SqlParameterMasker.sanitize("SELECT foo$$bar FROM t")
        );
    }

    @Test
    void shouldMaskSnakeKebabSensitiveKeysAndBase64BearerTokens() {
        SensitiveDataMasker masker = new SensitiveDataMasker(Set.of());
        Map<String, String> masked = masker.maskAttributes(Map.of(
                "access_key", "ak_1",
                "access-key", "ak_2",
                "card_number", "4111",
                "card-number", "4222",
                "credit_card", "4333",
                "credit-card", "4444",
                "private_key", "pk_1",
                "private-key", "pk_2",
                "auth", "Bearer abc+def/123=="
        ));

        assertEquals(SensitiveDataMasker.MASK, masked.get("access_key"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("access-key"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("card_number"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("card-number"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("credit_card"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("credit-card"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("private_key"));
        assertEquals(SensitiveDataMasker.MASK, masked.get("private-key"));
        assertEquals("Bearer [MASKED]", masked.get("auth"));
    }
}

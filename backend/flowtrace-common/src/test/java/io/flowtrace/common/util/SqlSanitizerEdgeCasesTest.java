package io.flowtrace.common.util;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SqlSanitizerEdgeCasesTest {

    static Stream<Arguments> nastySqlCases() {
        return Stream.of(
                Arguments.of(
                        "INSERT INTO notes (author, body) VALUES ('O''Reilly', 'It\\'s a \\'test\\' with 123')",
                        "INSERT INTO notes (author, body) VALUES (?, ?)"
                ),
                Arguments.of(
                        "SELECT * FROM files WHERE path = 'C:\\\\' AND password = 'hunter2'",
                        "SELECT * FROM files WHERE path = ? AND password = ?"
                ),
                Arguments.of(
                        "/* secret_password = '123' */ SELECT id FROM users WHERE token = 'tok_abc' /* another 'unclosed */",
                        "SELECT id FROM users WHERE token = ?"
                ),
                Arguments.of(
                        "SELECT id -- 'unclosed quote in comment\nFROM users WHERE pin = 9876 -- trailing 'quote",
                        "SELECT id FROM users WHERE pin = ?"
                ),
                Arguments.of(
                        "SELECT -1, -42.5, 1e5, 1E-5, 2.5e+10, -3.14E-2 FROM calc WHERE x=-1 AND y=b-1",
                        "SELECT ?, ?, ?, ?, ?, ? FROM calc WHERE x=? AND y=b-?"
                ),
                Arguments.of(
                        "SELECT * FROM orders WHERE id IN (1, 2, 3, -4, 5.5) AND status NOT IN ('NEW', 'OLD', 'O''K')",
                        "SELECT * FROM orders WHERE id IN (?) AND status NOT IN (?)"
                ),
                Arguments.of(
                        "SELECT * FROM orders WHERE id IN (\n  1,\n  2,\n  3\n)",
                        "SELECT * FROM orders WHERE id IN (?)"
                ),
                Arguments.of(
                        "WITH cte AS (\n  SELECT user_id, 'secret_cte' AS tag\n  FROM logs\n  WHERE created_at >= '2026-01-01'\n)\nSELECT * FROM cte WHERE user_id = 42",
                        "WITH cte AS ( SELECT user_id, ? AS tag FROM logs WHERE created_at >= ? ) SELECT * FROM cte WHERE user_id = ?"
                ),
                Arguments.of(
                        "SELECT \"col1\", \"my\"\"col\", \"123\" FROM \"table_2\" WHERE \"col1\" = 'val'",
                        "SELECT \"col1\", \"my\"\"col\", \"123\" FROM \"table_2\" WHERE \"col1\" = ?"
                ),
                Arguments.of(
                        "SELECT * FROM users WHERE secret = 'unterminated_secret_123",
                        "SELECT * FROM users WHERE secret = ?"
                ),
                Arguments.of(
                        "SELECT/*c*/1+2,'abc'/*d*/FROM t",
                        "SELECT ?+?,? FROM t"
                )
        );
    }

    @ParameterizedTest
    @MethodSource("nastySqlCases")
    void shouldSanitizeNastySqlInputsWithoutLeakingLiterals(String rawSql, String expected) {
        assertEquals(expected, SqlSanitizer.sanitize(rawSql));
    }
}

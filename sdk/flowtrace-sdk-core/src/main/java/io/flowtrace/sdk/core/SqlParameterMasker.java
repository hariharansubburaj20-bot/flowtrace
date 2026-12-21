package io.flowtrace.sdk.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parameterizes SQL statements by replacing string literals, numeric constants,
 * and IN (...) value lists with '?' placeholders while safely handling escaped quotes
 * and SQL comments (-- and /* *\/), and masks JDBC bind parameters when enabled.
 * <p>
 * Sanitization rules are kept in strict parity with {@code io.flowtrace.common.util.SqlSanitizer}.
 */
public final class SqlParameterMasker {

    private static final Pattern IN_LIST_PATTERN = Pattern.compile("(?i)\\bIN\\s*\\(\\s*\\?(?:\\s*,\\s*\\?)+\\s*\\)");
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern INSERT_VALUES_PREFIX_PATTERN = Pattern.compile(
            "(?is)\\bINSERT\\s+(?:INTO\\s+)?([`\"\\[]?[a-zA-Z0-9_.]+[`\"\\]]?)\\s*\\(([^)]+)\\)\\s*VALUES\\s*");
    private static final Pattern ASSIGN_OR_PREDICATE_PATTERN = Pattern.compile(
            "(?is)(?:[`\"\\[]?([a-zA-Z_][a-zA-Z0-9_]*)[`\"\\]]?\\s*(?:=|!=|<>|>=|<=|>|<|LIKE|ILIKE)\\s*\\?)");
    private static final Pattern TABLE_FROM_PATTERN = Pattern.compile(
            "(?is)\\bFROM\\s+([`\"\\[]?[a-zA-Z0-9_.]+[`\"\\]]?)");
    private static final Pattern TABLE_INSERT_PATTERN = Pattern.compile(
            "(?is)\\bINSERT\\s+(?:INTO\\s+)?([`\"\\[]?[a-zA-Z0-9_.]+[`\"\\]]?)");
    private static final Pattern TABLE_UPDATE_PATTERN = Pattern.compile(
            "(?is)\\bUPDATE\\s+([`\"\\[]?[a-zA-Z0-9_.]+[`\"\\]]?)");
    private static final Pattern TABLE_DELETE_PATTERN = Pattern.compile(
            "(?is)\\bDELETE\\s+(?:FROM\\s+)?([`\"\\[]?[a-zA-Z0-9_.]+[`\"\\]]?)");
    private static final Pattern TABLE_MERGE_PATTERN = Pattern.compile(
            "(?is)\\bMERGE\\s+INTO\\s+([`\"\\[]?[a-zA-Z0-9_.]+[`\"\\]]?)");

    private static final SensitiveDataMasker DEFAULT_MASKER = new SensitiveDataMasker(Set.of());

    private SqlParameterMasker() {
    }

    public static String sanitize(String sql) {
        if (sql == null) {
            return null;
        }
        String trimmed = sql.trim();
        if (trimmed.isEmpty()) {
            return "";
        }

        StringBuilder out = new StringBuilder(trimmed.length());
        int len = trimmed.length();
        int i = 0;

        while (i < len) {
            char c = trimmed.charAt(i);

            // Single-line SQL comment: -- ...
            if (c == '-' && i + 1 < len && trimmed.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && trimmed.charAt(i) != '\n') {
                    i++;
                }
                appendSpaceIfNeeded(out);
                continue;
            }

            // Block SQL comment: /* ... */
            if (c == '/' && i + 1 < len && trimmed.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(trimmed.charAt(i) == '*' && trimmed.charAt(i + 1) == '/')) {
                    i++;
                }
                if (i + 1 < len) {
                    i += 2;
                } else {
                    i = len;
                }
                appendSpaceIfNeeded(out);
                continue;
            }

            // Single-quoted string literal: '...' with '' or \' escapes
            if (c == '\'') {
                i++;
                while (i < len) {
                    char sc = trimmed.charAt(i);
                    if (sc == '\\' && i + 1 < len) {
                        i += 2;
                        continue;
                    }
                    if (sc == '\'') {
                        if (i + 1 < len && trimmed.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                out.append('?');
                continue;
            }

            // Double-quoted identifier: "..." (preserve identifier intact)
            if (c == '"') {
                out.append(c);
                i++;
                while (i < len) {
                    char dc = trimmed.charAt(i);
                    out.append(dc);
                    i++;
                    if (dc == '"') {
                        if (i < len && trimmed.charAt(i) == '"') {
                            out.append('"');
                            i++;
                            continue;
                        }
                        break;
                    }
                }
                continue;
            }

            // PostgreSQL dollar-quoted string literal: $$...$$ or $tag$...$tag$
            if (c == '$') {
                String dollarTag = parseDollarQuoteTag(trimmed, i);
                if (dollarTag != null) {
                    int closeIdx = trimmed.indexOf(dollarTag, i + dollarTag.length());
                    if (closeIdx >= 0) {
                        out.append('?');
                        i = closeIdx + dollarTag.length();
                        continue;
                    } else if (i == 0 || !isIdentifierChar(trimmed.charAt(i - 1))) {
                        out.append('?');
                        i = len;
                        continue;
                    }
                }
            }

            // Negative/positive leading-dot decimals (.5, -.5, +.5) and numeric literals
            boolean startsWithSignAndDot = (c == '-' || c == '+')
                    && i + 2 < len
                    && trimmed.charAt(i + 1) == '.'
                    && Character.isDigit(trimmed.charAt(i + 2))
                    && isUnarySignBoundaryBefore(trimmed, i);
            boolean startsWithDot = c == '.'
                    && i + 1 < len
                    && Character.isDigit(trimmed.charAt(i + 1))
                    && isNumericBoundaryBefore(trimmed, i);
            boolean startsWithSignAndDigit = c == '-'
                    && i + 1 < len
                    && Character.isDigit(trimmed.charAt(i + 1))
                    && isUnarySignBoundaryBefore(trimmed, i);
            boolean startsWithDigit = Character.isDigit(c)
                    && isNumericBoundaryBefore(trimmed, i);

            if (startsWithSignAndDot || startsWithDot || startsWithSignAndDigit || startsWithDigit) {
                int j = i;
                boolean seenDot = false;
                if (startsWithSignAndDot) {
                    j += 2;
                    seenDot = true;
                } else if (startsWithDot) {
                    j += 1;
                    seenDot = true;
                } else if (startsWithSignAndDigit) {
                    j += 1;
                }
                while (j < len) {
                    char nc = trimmed.charAt(j);
                    if (Character.isDigit(nc)) {
                        j++;
                    } else if (nc == '.' && !seenDot && j + 1 < len && Character.isDigit(trimmed.charAt(j + 1))) {
                        seenDot = true;
                        j++;
                    } else if ((nc == 'e' || nc == 'E') && j + 1 < len) {
                        int expNext = j + 1;
                        if ((trimmed.charAt(expNext) == '+' || trimmed.charAt(expNext) == '-')
                                && expNext + 1 < len && Character.isDigit(trimmed.charAt(expNext + 1))) {
                            j = expNext + 2;
                        } else if (Character.isDigit(trimmed.charAt(expNext))) {
                            j = expNext + 1;
                        } else {
                            break;
                        }
                    } else {
                        break;
                    }
                }
                if (j >= len || !isIdentifierChar(trimmed.charAt(j))) {
                    out.append('?');
                    i = j;
                    continue;
                }
            }

            out.append(c);
            i++;
        }

        String collapsed = WHITESPACE_PATTERN.matcher(out.toString()).replaceAll(" ").trim();
        Matcher inMatcher = IN_LIST_PATTERN.matcher(collapsed);
        return inMatcher.replaceAll("IN (?)");
    }

    public static String mask(String sql) {
        return sanitize(sql);
    }

    /**
     * Safely formats named bind parameters when {@code includeMaskedParams} is enabled.
     * Returns an empty map by default when {@code includeMaskedParams} is {@code false}.
     */
    public static Map<String, String> maskBindParameters(
            Map<String, ?> bindParameters,
            boolean includeMaskedParams,
            SensitiveDataMasker sensitiveDataMasker) {
        if (!includeMaskedParams || bindParameters == null || bindParameters.isEmpty()) {
            return Map.of();
        }
        SensitiveDataMasker effectiveMasker = sensitiveDataMasker != null ? sensitiveDataMasker : DEFAULT_MASKER;
        Map<String, String> raw = new LinkedHashMap<>();
        for (Map.Entry<String, ?> entry : bindParameters.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            Object val = entry.getValue();
            raw.put(key, val == null ? "null" : String.valueOf(val));
        }
        return Collections.unmodifiableMap(effectiveMasker.maskAttributes(raw));
    }

    /**
     * Safely formats positional JDBC bind parameters (1-based) when {@code includeMaskedParams} is enabled.
     * Attempts to infer column names from the SQL statement so sensitive columns (e.g. password, token, secret)
     * are replaced with {@code [MASKED]}. Returns an empty map when {@code includeMaskedParams} is {@code false}.
     */
    public static Map<String, String> maskIndexedParameters(
            String sql,
            Map<Integer, ?> indexedParams,
            boolean includeMaskedParams,
            SensitiveDataMasker sensitiveDataMasker) {
        if (!includeMaskedParams || indexedParams == null || indexedParams.isEmpty()) {
            return Map.of();
        }
        SensitiveDataMasker effectiveMasker = sensitiveDataMasker != null ? sensitiveDataMasker : DEFAULT_MASKER;
        Map<Integer, String> inferredNames = inferParameterNames(sql);
        Map<Integer, Object> sorted = new TreeMap<>(indexedParams);
        Map<String, String> result = new LinkedHashMap<>();

        for (Map.Entry<Integer, Object> entry : sorted.entrySet()) {
            Integer index = entry.getKey();
            if (index == null) {
                continue;
            }
            String attrKey = "db.statement.param." + index;
            String inferredCol = inferredNames.get(index);
            Object val = entry.getValue();

            if ((inferredCol != null && effectiveMasker.isSensitiveKey(inferredCol))
                    || effectiveMasker.isSensitiveKey(attrKey)) {
                result.put(attrKey, SensitiveDataMasker.MASK);
            } else if (val == null) {
                result.put(attrKey, "null");
            } else {
                String maskedVal = effectiveMasker.maskAttributes(Map.of(attrKey, String.valueOf(val))).get(attrKey);
                result.put(attrKey, maskedVal);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    public static String extractOperation(String sql) {
        String sanitized = stripLeadingComments(sql);
        if (sanitized == null || sanitized.isEmpty()) {
            return null;
        }
        int end = 0;
        while (end < sanitized.length() && Character.isLetter(sanitized.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return null;
        }
        return sanitized.substring(0, end).toUpperCase(Locale.ROOT);
    }

    public static String extractTable(String sql) {
        String cleaned = stripLeadingComments(sql);
        if (cleaned == null || cleaned.isEmpty()) {
            return null;
        }
        String op = extractOperation(cleaned);
        if (op == null) {
            return null;
        }
        Matcher matcher = switch (op) {
            case "INSERT" -> TABLE_INSERT_PATTERN.matcher(cleaned);
            case "UPDATE" -> TABLE_UPDATE_PATTERN.matcher(cleaned);
            case "DELETE" -> TABLE_DELETE_PATTERN.matcher(cleaned);
            case "MERGE" -> TABLE_MERGE_PATTERN.matcher(cleaned);
            default -> TABLE_FROM_PATTERN.matcher(cleaned);
        };
        if (matcher.find()) {
            return cleanIdentifier(matcher.group(1));
        }
        return null;
    }

    private static Map<Integer, String> inferParameterNames(String sql) {
        if (sql == null || sql.isBlank()) {
            return Map.of();
        }

        // Scan original SQL so literals are never turned into '?' and '?' inside
        // comments, string literals, or quoted identifiers are ignored.
        StringBuilder normalized = new StringBuilder(sql.length());
        List<Integer> placeholderPositions = new ArrayList<>();
        int len = sql.length();
        int i = 0;

        while (i < len) {
            char c = sql.charAt(i);

            // Single-line SQL comment: -- ...
            if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                appendSpaceIfNeeded(normalized);
                continue;
            }

            // Block SQL comment: /* ... */
            if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = (i + 1 < len) ? i + 2 : len;
                appendSpaceIfNeeded(normalized);
                continue;
            }

            // Single-quoted string literal: '...' -> _LIT_
            if (c == '\'') {
                i++;
                while (i < len) {
                    char sc = sql.charAt(i);
                    if (sc == '\\' && i + 1 < len) {
                        i += 2;
                        continue;
                    }
                    if (sc == '\'') {
                        if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                normalized.append("_LIT_");
                continue;
            }

            // PostgreSQL dollar-quoted string literal: $$...$$ or $tag$...$tag$ -> _LIT_
            if (c == '$') {
                String dollarTag = parseDollarQuoteTag(sql, i);
                if (dollarTag != null) {
                    int closeIdx = sql.indexOf(dollarTag, i + dollarTag.length());
                    if (closeIdx >= 0) {
                        normalized.append("_LIT_");
                        i = closeIdx + dollarTag.length();
                        continue;
                    } else if (i == 0 || !isIdentifierChar(sql.charAt(i - 1))) {
                        normalized.append("_LIT_");
                        i = len;
                        continue;
                    }
                }
            }

            // Quoted identifiers ("...", `...`, [...]) - preserve text without treating inner '?' as bind params
            if (c == '"' || c == '`' || c == '[') {
                char closeChar = (c == '[') ? ']' : c;
                normalized.append(c);
                i++;
                while (i < len) {
                    char qc = sql.charAt(i);
                    normalized.append(qc);
                    i++;
                    if (qc == closeChar) {
                        if ((c == '"' || c == '`') && i < len && sql.charAt(i) == closeChar) {
                            normalized.append(closeChar);
                            i++;
                            continue;
                        }
                        break;
                    }
                }
                continue;
            }

            if (c == '?') {
                placeholderPositions.add(normalized.length());
                normalized.append('?');
                i++;
                continue;
            }

            normalized.append(c);
            i++;
        }

        if (placeholderPositions.isEmpty()) {
            return Map.of();
        }

        String structuralSql = normalized.toString();
        Map<Integer, String> map = new LinkedHashMap<>();

        Matcher insertMatcher = INSERT_VALUES_PREFIX_PATTERN.matcher(structuralSql);
        while (insertMatcher.find()) {
            String[] cols = insertMatcher.group(2).split(",");
            mapInsertTuples(structuralSql, insertMatcher.end(), cols, placeholderPositions, map);
        }

        Matcher predMatcher = ASSIGN_OR_PREDICATE_PATTERN.matcher(structuralSql);
        while (predMatcher.find()) {
            int qPos = predMatcher.end() - 1;
            int oneBasedIndex = placeholderPositions.indexOf(qPos) + 1;
            if (oneBasedIndex > 0) {
                map.putIfAbsent(oneBasedIndex, cleanIdentifier(predMatcher.group(1)));
            }
        }
        return map;
    }

    private static void mapInsertTuples(
            String sql,
            int pos,
            String[] cols,
            List<Integer> placeholderPositions,
            Map<Integer, String> map) {
        int len = sql.length();
        int cursor = pos;
        while (cursor < len) {
            while (cursor < len && Character.isWhitespace(sql.charAt(cursor))) {
                cursor++;
            }
            if (cursor >= len || sql.charAt(cursor) != '(') {
                break;
            }
            int tupleStart = cursor + 1;
            int depth = 1;
            int slotStart = tupleStart;
            int colIdx = 0;
            cursor++;

            while (cursor < len && depth > 0) {
                char ch = sql.charAt(cursor);
                if (ch == '(') {
                    depth++;
                } else if (ch == ')') {
                    depth--;
                    if (depth == 0) {
                        assignPlaceholdersInRange(slotStart, cursor, colIdx, cols, placeholderPositions, map);
                        cursor++;
                        break;
                    }
                } else if (ch == ',' && depth == 1) {
                    assignPlaceholdersInRange(slotStart, cursor, colIdx, cols, placeholderPositions, map);
                    colIdx++;
                    slotStart = cursor + 1;
                }
                cursor++;
            }

            while (cursor < len && Character.isWhitespace(sql.charAt(cursor))) {
                cursor++;
            }
            if (cursor < len && sql.charAt(cursor) == ',') {
                cursor++;
            } else {
                break;
            }
        }
    }

    private static void assignPlaceholdersInRange(
            int start,
            int end,
            int colIdx,
            String[] cols,
            List<Integer> placeholderPositions,
            Map<Integer, String> map) {
        if (colIdx < 0 || colIdx >= cols.length) {
            return;
        }
        String colName = cleanIdentifier(cols[colIdx]);
        for (int pIdx = 0; pIdx < placeholderPositions.size(); pIdx++) {
            int qPos = placeholderPositions.get(pIdx);
            if (qPos >= start && qPos < end) {
                map.putIfAbsent(pIdx + 1, colName);
            }
        }
    }

    private static String parseDollarQuoteTag(String s, int dollarPos) {
        int len = s.length();
        if (dollarPos + 1 >= len) {
            return null;
        }
        char next = s.charAt(dollarPos + 1);
        if (next == '$') {
            return "$$";
        }
        if (!Character.isLetter(next) && next != '_') {
            return null;
        }
        int j = dollarPos + 2;
        while (j < len) {
            char ch = s.charAt(j);
            if (ch == '$') {
                return s.substring(dollarPos, j + 1);
            }
            if (!isIdentifierChar(ch)) {
                return null;
            }
            j++;
        }
        return null;
    }

    private static String stripLeadingComments(String sql) {
        if (sql == null) {
            return null;
        }
        String s = sql.trim();
        int i = 0;
        int len = s.length();
        while (i < len) {
            while (i < len && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
            if (i + 1 < len && s.charAt(i) == '-' && s.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && s.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (i + 1 < len && s.charAt(i) == '/' && s.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) {
                    i++;
                }
                i = (i + 1 < len) ? i + 2 : len;
                continue;
            }
            break;
        }
        return s.substring(i).trim();
    }

    private static String cleanIdentifier(String raw) {
        if (raw == null) {
            return null;
        }
        return raw.replace("\"", "")
                .replace("`", "")
                .replace("[", "")
                .replace("]", "")
                .trim();
    }

    private static void appendSpaceIfNeeded(StringBuilder sb) {
        if (!sb.isEmpty() && !Character.isWhitespace(sb.charAt(sb.length() - 1))) {
            sb.append(' ');
        }
    }

    private static boolean isNumericBoundaryBefore(String s, int index) {
        if (index == 0) {
            return true;
        }
        char prev = s.charAt(index - 1);
        return !isIdentifierChar(prev) && prev != '.' && prev != '$';
    }

    private static boolean isUnarySignBoundaryBefore(String s, int index) {
        if (index == 0) {
            return true;
        }
        char prev = s.charAt(index - 1);
        return !isIdentifierChar(prev) && prev != '.' && prev != ')' && prev != '\'' && prev != '"';
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}

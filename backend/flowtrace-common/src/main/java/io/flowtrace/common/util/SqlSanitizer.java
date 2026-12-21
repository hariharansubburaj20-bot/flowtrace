package io.flowtrace.common.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parameterizes SQL statements by replacing string literals (including PostgreSQL dollar-quoted
 * literals), numeric constants (including leading-dot decimals), and IN (...) value lists with '?'
 * placeholders while safely handling escaped quotes and SQL comments (-- and /* *\/).
 * <p>
 * Rules are kept in strict parity with {@code io.flowtrace.sdk.core.SqlParameterMasker}.
 */
public final class SqlSanitizer {

    private static final Pattern IN_LIST_PATTERN = Pattern.compile("(?i)\\bIN\\s*\\(\\s*\\?(?:\\s*,\\s*\\?)+\\s*\\)");
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");

    private SqlSanitizer() {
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

            // PostgreSQL dollar-quoted string literal: $$...$$ or $tag$...$tag$
            if (c == '$') {
                int openEnd = findDollarQuoteDelimiterEnd(trimmed, i);
                if (openEnd > i) {
                    String delim = trimmed.substring(i, openEnd);
                    int closeIdx = trimmed.indexOf(delim, openEnd);
                    if (closeIdx >= 0) {
                        out.append('?');
                        i = closeIdx + delim.length();
                        continue;
                    } else if (i == 0 || !isIdentifierChar(trimmed.charAt(i - 1))) {
                        out.append('?');
                        i = len;
                        continue;
                    }
                }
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

            // Numeric literals (including leading-dot decimals like .5, -.5, +.5)
            boolean startsWithLeadingDot = c == '.'
                    && i + 1 < len
                    && Character.isDigit(trimmed.charAt(i + 1))
                    && isNumericBoundaryBefore(trimmed, i);
            boolean startsWithSignedLeadingDot = (c == '-' || c == '+')
                    && i + 2 < len
                    && trimmed.charAt(i + 1) == '.'
                    && Character.isDigit(trimmed.charAt(i + 2))
                    && isUnarySignBoundaryBefore(trimmed, i);
            boolean startsWithDigitOrNegDigit = (c == '-' && i + 1 < len && Character.isDigit(trimmed.charAt(i + 1)) && isUnarySignBoundaryBefore(trimmed, i))
                    || (Character.isDigit(c) && isNumericBoundaryBefore(trimmed, i));

            if (startsWithLeadingDot || startsWithSignedLeadingDot || startsWithDigitOrNegDigit) {
                int j;
                boolean seenDot;
                if (startsWithLeadingDot) {
                    j = i + 1;
                    seenDot = true;
                } else if (startsWithSignedLeadingDot) {
                    j = i + 2;
                    seenDot = true;
                } else {
                    j = i + (c == '-' ? 1 : 0);
                    seenDot = false;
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
                                && expNext + 1 < len
                                && Character.isDigit(trimmed.charAt(expNext + 1))) {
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
                // Check trailing boundary is not identifier char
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

    private static int findDollarQuoteDelimiterEnd(String s, int start) {
        int len = s.length();
        int k = start + 1;
        if (k >= len) {
            return -1;
        }
        if (s.charAt(k) == '$') {
            return k + 1;
        }
        if (!isDollarTagStart(s.charAt(k))) {
            return -1;
        }
        k++;
        while (k < len && isDollarTagChar(s.charAt(k))) {
            k++;
        }
        if (k < len && s.charAt(k) == '$') {
            return k + 1;
        }
        return -1;
    }

    private static boolean isDollarTagStart(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_';
    }

    private static boolean isDollarTagChar(char c) {
        return isDollarTagStart(c) || (c >= '0' && c <= '9');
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

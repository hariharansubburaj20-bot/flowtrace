package io.flowtrace.api.baseline;

import io.flowtrace.api.baseline.BaselineDtos.AssertionType;
import io.flowtrace.api.baseline.BaselineDtos.QaAssertionRule;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class SensitiveAttributeGuard {

    static final String MASK = "[MASKED]";

    private static final Set<String> SENSITIVE_FRAGMENTS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "authorization",
            "cookie", "apikey", "accesskey", "privatekey",
            "secretkey", "credential",
            "creditcard", "cardnumber", "cvv", "cvc", "ssn", "pan", "pin"
    );

    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)(bearer\\s+)[a-z0-9._\\-+/=]+");

    private SensitiveAttributeGuard() {
    }

    static boolean isSensitiveKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT).trim().replace("_", "").replace("-", "");
        for (String fragment : SENSITIVE_FRAGMENTS) {
            if (normalized.contains(fragment)) {
                return true;
            }
        }
        return false;
    }

    static boolean isUnsafeSensitiveRule(QaAssertionRule rule) {
        if (rule == null || rule.type() == null) {
            return false;
        }
        if (rule.type() != AssertionType.ATTR_EQUALS && rule.type() != AssertionType.ATTR_REGEX) {
            return false;
        }
        if (!isSensitiveKey(rule.attributeKey())) {
            return false;
        }
        String expected = rule.expected();
        if (expected == null) {
            return true;
        }
        if (rule.type() == AssertionType.ATTR_EQUALS) {
            return !MASK.equals(expected.trim());
        }
        // For ATTR_REGEX on a sensitive key, only patterns explicitly matching the [MASKED] placeholder are safe
        String trimmed = expected.trim();
        return !(trimmed.equals(MASK)
                || trimmed.equals("\\[MASKED\\]")
                || trimmed.equals("^\\[MASKED\\]$"));
    }

    static Map<String, String> maskAttributes(Map<String, String> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return Map.of();
        }
        Map<String, String> masked = new LinkedHashMap<>(attributes.size());
        for (Map.Entry<String, String> entry : attributes.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (isSensitiveKey(key)) {
                masked.put(key, MASK);
            } else if (val != null) {
                masked.put(key, BEARER_PATTERN.matcher(val).replaceAll("$1" + MASK));
            }
        }
        return masked;
    }
}

package io.flowtrace.sdk.core;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class SensitiveDataMasker {

    public static final String MASK = "[MASKED]";

    private static final Set<String> DEFAULT_SENSITIVE_FRAGMENTS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "authorization",
            "cookie", "apikey", "accesskey", "privatekey",
            "creditcard", "cardnumber", "cvv", "cvc", "ssn", "pan", "pin"
    );

    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)(bearer\\s+)[a-z0-9._\\-+/=]+");

    private final Set<String> sensitiveFragments;

    public SensitiveDataMasker(Set<String> customMaskedKeys) {
        this.sensitiveFragments = new HashSet<>(DEFAULT_SENSITIVE_FRAGMENTS);
        if (customMaskedKeys != null) {
            customMaskedKeys.stream()
                    .filter(k -> k != null && !k.isBlank())
                    .map(SensitiveDataMasker::normalizeKey)
                    .filter(k -> !k.isEmpty())
                    .forEach(this.sensitiveFragments::add);
        }
    }

    public Map<String, String> maskAttributes(Map<String, String> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return Map.of();
        }
        Map<String, String> sanitized = new HashMap<>(attributes.size());
        for (Map.Entry<String, String> entry : attributes.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (isSensitiveKey(key)) {
                sanitized.put(key, MASK);
            } else if (value != null) {
                sanitized.put(key, BEARER_PATTERN.matcher(value).replaceAll("$1" + MASK));
            }
        }
        return sanitized;
    }

    public boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = normalizeKey(key);
        for (String fragment : sensitiveFragments) {
            if (normalized.contains(fragment)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeKey(String key) {
        return key.toLowerCase(Locale.ROOT)
                .trim()
                .replace("_", "")
                .replace("-", "");
    }
}

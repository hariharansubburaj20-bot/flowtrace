package io.flowtrace.api.crypto;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

@Component
public class SecurityStartupValidator {

    private static final int MIN_SECRET_BYTES = 32;
    private static final List<String> WEAK_SUBSTRINGS = List.of(
            "dev-only",
            "change-this",
            "change_me",
            "changeme",
            "flowtrace-local-",
            "placeholder",
            "example"
    );

    private final Environment environment;
    private final String jwtSecret;
    private final String masterKey;

    public SecurityStartupValidator(
            Environment environment,
            @Value("${flowtrace.security.jwt.secret}") String jwtSecret,
            @Value("${flowtrace.security.master-key}") String masterKey) {
        this.environment = environment;
        this.jwtSecret = jwtSecret;
        this.masterKey = masterKey;
    }

    @PostConstruct
    public void validateOnStartup() {
        if (environment.acceptsProfiles(Profiles.of("prod"))) {
            validateProductionSecrets(jwtSecret, masterKey);
        }
    }

    public static void validateProductionSecrets(String jwtSecret, String masterKey) {
        if (isWeakOrDefault(jwtSecret)) {
            throw new IllegalStateException(
                    "FLOWTRACE_JWT_SECRET must be at least 32 bytes and not a default dev value in prod profile");
        }
        if (isWeakOrDefault(masterKey)) {
            throw new IllegalStateException(
                    "FLOWTRACE_MASTER_KEY must be at least 32 bytes and not a default dev value in prod profile");
        }
    }

    private static boolean isWeakOrDefault(String value) {
        if (value == null || value.isBlank()) {
            return true;
        }
        if (value.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            return true;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return WEAK_SUBSTRINGS.stream().anyMatch(lower::contains);
    }
}

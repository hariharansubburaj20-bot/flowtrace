package io.flowtrace.sdk.core;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SensitiveDataMaskerTest {

    @Test
    void shouldMaskDefaultAndCustomSensitiveKeys() {
        SensitiveDataMasker masker = new SensitiveDataMasker(Set.of("iban"));
        Map<String, String> result = masker.maskAttributes(Map.of(
                "user.password", "s3cr3t",
                "http.header.authorization", "Bearer eyJhbGciOi...",
                "customer.iban", "DE89370400440532013000",
                "http.method", "POST",
                "notes", "Forwarded Bearer abc123xyz"
        ));

        assertEquals(SensitiveDataMasker.MASK, result.get("user.password"));
        assertEquals(SensitiveDataMasker.MASK, result.get("http.header.authorization"));
        assertEquals(SensitiveDataMasker.MASK, result.get("customer.iban"));
        assertEquals("POST", result.get("http.method"));
        assertEquals("Forwarded Bearer [MASKED]", result.get("notes"));
    }
}

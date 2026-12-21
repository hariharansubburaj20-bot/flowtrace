package io.flowtrace.api.crypto;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityStartupValidatorAndCryptoTest {

    private static final String STRONG_JWT = "prod-jwt-secret-9f8e7d6c5b4a39281726354455667788";
    private static final String STRONG_MASTER = "prod-master-key-1a2b3c4d5e6f708192a3b4c5d6e7f809";

    @Test
    void prodProfileRejectsDefaultWeakOrShortSecrets() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("spring.profiles.active", "prod");
        prodEnv.setActiveProfiles("prod");

        // Default dev-only JWT secret
        assertThatThrownBy(() -> new SecurityStartupValidator(
                prodEnv,
                "dev-only-change-this-32-byte-minimum-secret-key-2026",
                STRONG_MASTER
        ).validateOnStartup())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FLOWTRACE_JWT_SECRET");

        // Default dev-only master key
        assertThatThrownBy(() -> new SecurityStartupValidator(
                prodEnv,
                STRONG_JWT,
                "dev-only-change-this-32-byte-master-key-2026"
        ).validateOnStartup())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FLOWTRACE_MASTER_KEY");

        // Case-insensitive "CHANGE-THIS" check
        assertThatThrownBy(() -> new SecurityStartupValidator(
                prodEnv,
                "PLEASE-CHANGE-THIS-SECRET-KEY-32-BYTES-LONG-1234",
                STRONG_MASTER
        ).validateOnStartup())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FLOWTRACE_JWT_SECRET");

        // 31-byte secret (1 byte short of 32-byte minimum)
        assertThatThrownBy(() -> new SecurityStartupValidator(
                prodEnv,
                "1234567890123456789012345678901",
                STRONG_MASTER
        ).validateOnStartup())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FLOWTRACE_JWT_SECRET");

        // Blank master key
        assertThatThrownBy(() -> new SecurityStartupValidator(
                prodEnv,
                STRONG_JWT,
                "   "
        ).validateOnStartup())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FLOWTRACE_MASTER_KEY");
    }

    @Test
    void prodProfileAcceptsStrongSecretsAndNonProdAllowsDefaults() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        assertThatCode(() -> new SecurityStartupValidator(prodEnv, STRONG_JWT, STRONG_MASTER).validateOnStartup())
                .doesNotThrowAnyException();

        // Exact 32-byte boundary
        assertThatCode(() -> new SecurityStartupValidator(
                prodEnv,
                "12345678901234567890123456789012",
                "abcdefghijklmnopqrstuvwxyz123456"
        ).validateOnStartup()).doesNotThrowAnyException();

        // Non-prod allows default dev secrets
        MockEnvironment devEnv = new MockEnvironment();
        devEnv.setActiveProfiles("test");
        assertThatCode(() -> new SecurityStartupValidator(
                devEnv,
                "dev-only-change-this-32-byte-minimum-secret-key-2026",
                "dev-only-change-this-32-byte-master-key-2026"
        ).validateOnStartup()).doesNotThrowAnyException();
    }

    @Test
    void secretsEncryptionServiceRoundTripsAndDetectsTampering() {
        SecretsEncryptionService crypto = new SecretsEncryptionService(STRONG_MASTER);

        String cipher1 = crypto.encrypt("super-secret-webhook-signing-key");
        String cipher2 = crypto.encrypt("super-secret-webhook-signing-key");

        assertThat(cipher1).startsWith("enc:v1:");
        assertThat(cipher2).startsWith("enc:v1:");
        assertThat(cipher1).isNotEqualTo(cipher2); // Unique random GCM IV
        assertThat(crypto.decrypt(cipher1)).isEqualTo("super-secret-webhook-signing-key");
        assertThat(crypto.decrypt(cipher2)).isEqualTo("super-secret-webhook-signing-key");

        assertThat(crypto.encrypt(null)).isNull();
        assertThat(crypto.decrypt(null)).isNull();

        // Tampered payload fails GCM authentication tag
        String tampered = cipher1.substring(0, cipher1.length() - 2)
                + (cipher1.endsWith("AA") ? "BB" : "AA");
        assertThatThrownBy(() -> crypto.decrypt(tampered))
                .isInstanceOf(IllegalStateException.class);

        // Wrong master key fails decryption
        SecretsEncryptionService otherCrypto = new SecretsEncryptionService(STRONG_JWT);
        assertThatThrownBy(() -> otherCrypto.decrypt(cipher1))
                .isInstanceOf(IllegalStateException.class);
    }
}

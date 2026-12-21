package io.flowtrace.api.security;

import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class JwtServiceTest {

    @Test
    void shouldGenerateAndParseTenantScopedToken() {
        JwtService jwtService = new JwtService("test-secret-key-minimum-32-bytes-long-2026", 3600);
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();

        String token = jwtService.generateToken(userId, orgId, "alice@fintech.io", Role.ENGINEER);
        TenantPrincipal parsed = jwtService.parseToken(token);

        assertThat(parsed.userId()).isEqualTo(userId);
        assertThat(parsed.organizationId()).isEqualTo(orgId);
        assertThat(parsed.email()).isEqualTo("alice@fintech.io");
        assertThat(parsed.role()).isEqualTo(Role.ENGINEER);
    }
}

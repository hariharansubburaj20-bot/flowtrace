package io.flowtrace.api.sso;

import io.flowtrace.common.security.Role;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class SsoDtos {

    private SsoDtos() {
    }

    public record SsoConfigRequest(
            @NotNull SsoProviderType providerType,
            @NotBlank @Size(max = 120) String emailDomain,
            @NotBlank @Size(max = 512) String issuerUrl,
            @NotBlank @Size(max = 512) String ssoLoginUrl,
            @Size(max = 512) String tokenOrAcsUrl,
            String jwksOrCertPem,
            @Size(max = 255) String clientId,
            String clientSecret,
            Role defaultRole,
            Boolean enabled
    ) {
    }

    public record SsoConfigResponse(
            UUID id,
            UUID organizationId,
            SsoProviderType providerType,
            String emailDomain,
            String issuerUrl,
            String ssoLoginUrl,
            String tokenOrAcsUrl,
            String jwksOrCertPem,
            String clientId,
            Role defaultRole,
            boolean enabled,
            Instant updatedAt
    ) {
        public static SsoConfigResponse from(SsoConfig cfg) {
            return new SsoConfigResponse(
                    cfg.getId(),
                    cfg.getOrganizationId(),
                    cfg.getProviderType(),
                    cfg.getEmailDomain(),
                    cfg.getIssuerUrl(),
                    cfg.getSsoLoginUrl(),
                    cfg.getTokenOrAcsUrl(),
                    cfg.getJwksOrCertPem(),
                    cfg.getClientId(),
                    cfg.getDefaultRole(),
                    cfg.isEnabled(),
                    cfg.getUpdatedAt()
            );
        }
    }

    public record SsoDiscoveryResponse(
            boolean enabled,
            SsoProviderType providerType,
            String organizationSlug,
            String loginUrl
    ) {
    }
}

package io.flowtrace.api.sso;

import io.flowtrace.common.security.Role;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "sso_configs")
public class SsoConfig {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false, unique = true)
    private UUID organizationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "provider_type", nullable = false, length = 16)
    private SsoProviderType providerType;

    @Column(name = "email_domain", nullable = false, length = 120)
    private String emailDomain;

    @Column(name = "issuer_url", nullable = false, length = 512)
    private String issuerUrl;

    @Column(name = "sso_login_url", nullable = false, length = 512)
    private String ssoLoginUrl;

    @Column(name = "token_or_acs_url", length = 512)
    private String tokenOrAcsUrl;

    @Column(name = "jwks_or_cert_pem", columnDefinition = "TEXT")
    private String jwksOrCertPem;

    @Column(name = "client_id", length = 255)
    private String clientId;

    @Column(name = "client_secret_enc", columnDefinition = "TEXT")
    private String clientSecretEnc;

    @Enumerated(EnumType.STRING)
    @Column(name = "default_role", nullable = false, length = 32)
    private Role defaultRole = Role.ENGINEER;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = false;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SsoConfig() {
    }

    public SsoConfig(
            UUID id,
            UUID organizationId,
            SsoProviderType providerType,
            String emailDomain,
            String issuerUrl,
            String ssoLoginUrl,
            String tokenOrAcsUrl,
            String jwksOrCertPem,
            String clientId,
            String clientSecretEnc,
            Role defaultRole,
            boolean enabled) {
        this.id = id;
        this.organizationId = organizationId;
        this.providerType = providerType;
        this.emailDomain = emailDomain;
        this.issuerUrl = issuerUrl;
        this.ssoLoginUrl = ssoLoginUrl;
        this.tokenOrAcsUrl = tokenOrAcsUrl;
        this.jwksOrCertPem = jwksOrCertPem;
        this.clientId = clientId;
        this.clientSecretEnc = clientSecretEnc;
        this.defaultRole = defaultRole != null ? defaultRole : Role.ENGINEER;
        this.enabled = enabled;
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public SsoProviderType getProviderType() {
        return providerType;
    }

    public String getEmailDomain() {
        return emailDomain;
    }

    public String getIssuerUrl() {
        return issuerUrl;
    }

    public String getSsoLoginUrl() {
        return ssoLoginUrl;
    }

    public String getTokenOrAcsUrl() {
        return tokenOrAcsUrl;
    }

    public String getJwksOrCertPem() {
        return jwksOrCertPem;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientSecretEnc() {
        return clientSecretEnc;
    }

    public Role getDefaultRole() {
        return defaultRole;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void update(
            SsoProviderType providerType,
            String emailDomain,
            String issuerUrl,
            String ssoLoginUrl,
            String tokenOrAcsUrl,
            String jwksOrCertPem,
            String clientId,
            String clientSecretEnc,
            Role defaultRole,
            boolean enabled) {
        this.providerType = providerType;
        this.emailDomain = emailDomain;
        this.issuerUrl = issuerUrl;
        this.ssoLoginUrl = ssoLoginUrl;
        this.tokenOrAcsUrl = tokenOrAcsUrl;
        this.jwksOrCertPem = jwksOrCertPem;
        this.clientId = clientId;
        if (clientSecretEnc != null) {
            this.clientSecretEnc = clientSecretEnc;
        }
        this.defaultRole = defaultRole != null ? defaultRole : Role.ENGINEER;
        this.enabled = enabled;
        this.updatedAt = Instant.now();
    }
}

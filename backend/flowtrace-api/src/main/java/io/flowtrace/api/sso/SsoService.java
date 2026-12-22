package io.flowtrace.api.sso;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.crypto.SecretsEncryptionService;
import io.flowtrace.api.domain.Organization;
import io.flowtrace.api.domain.OrganizationMember;
import io.flowtrace.api.domain.User;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.OrganizationMemberRepository;
import io.flowtrace.api.repository.OrganizationRepository;
import io.flowtrace.api.repository.UserRepository;
import io.flowtrace.api.security.JwtService;
import io.flowtrace.api.security.OutboundUrlValidator;
import io.flowtrace.api.security.RlsContextHelper;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.api.service.AuthService.AuthResult;
import io.flowtrace.api.sso.OidcSsoValidator.OidcUserIdentity;
import io.flowtrace.api.sso.SamlSsoValidator.SamlUserIdentity;
import io.flowtrace.api.sso.SsoDtos.SsoConfigRequest;
import io.flowtrace.api.sso.SsoDtos.SsoConfigResponse;
import io.flowtrace.api.sso.SsoDtos.SsoDiscoveryResponse;
import io.flowtrace.api.sso.SsoStateStore.StoredState;
import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import java.security.SecureRandom;
import java.util.*;

@Service
public class SsoService {

    private final SsoConfigRepository ssoConfigRepository;
    private final OrganizationRepository organizationRepository;
    private final UserRepository userRepository;
    private final OrganizationMemberRepository memberRepository;
    private final SecretsEncryptionService encryptionService;
    private final SsoStateStore stateStore;
    private final OidcSsoValidator oidcValidator;
    private final SamlSsoValidator samlValidator;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final String apiBaseUrl;
    private final String frontendUrl;
    private final OutboundUrlValidator outboundUrlValidator;
    private final RlsContextHelper rlsContextHelper;
    private final EntityManager entityManager;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired
    public SsoService(
            SsoConfigRepository ssoConfigRepository,
            OrganizationRepository organizationRepository,
            UserRepository userRepository,
            OrganizationMemberRepository memberRepository,
            SecretsEncryptionService encryptionService,
            SsoStateStore stateStore,
            OidcSsoValidator oidcValidator,
            SamlSsoValidator samlValidator,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            @Value("${flowtrace.sso.base-url:http://localhost:8080}") String apiBaseUrl,
            @Value("${flowtrace.sso.frontend-url:http://localhost:5173}") String frontendUrl,
            OutboundUrlValidator outboundUrlValidator,
            RlsContextHelper rlsContextHelper,
            EntityManager entityManager) {
        this.ssoConfigRepository = ssoConfigRepository;
        this.organizationRepository = organizationRepository;
        this.userRepository = userRepository;
        this.memberRepository = memberRepository;
        this.encryptionService = encryptionService;
        this.stateStore = stateStore;
        this.oidcValidator = oidcValidator;
        this.samlValidator = samlValidator;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.apiBaseUrl = trimTrailingSlash(apiBaseUrl);
        this.frontendUrl = trimTrailingSlash(frontendUrl);
        this.outboundUrlValidator = outboundUrlValidator;
        this.rlsContextHelper = rlsContextHelper;
        this.entityManager = entityManager;
    }

    public SsoService(
            SsoConfigRepository ssoConfigRepository,
            OrganizationRepository organizationRepository,
            UserRepository userRepository,
            OrganizationMemberRepository memberRepository,
            SecretsEncryptionService encryptionService,
            SsoStateStore stateStore,
            OidcSsoValidator oidcValidator,
            SamlSsoValidator samlValidator,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            String apiBaseUrl,
            String frontendUrl) {
        this(ssoConfigRepository, organizationRepository, userRepository, memberRepository, encryptionService,
                stateStore, oidcValidator, samlValidator, passwordEncoder, jwtService, auditLogService,
                objectMapper, apiBaseUrl, frontendUrl, new OutboundUrlValidator(""), null, null);
    }

    @Transactional(readOnly = true)
    public SsoConfigResponse getConfig(UUID orgId) {
        requireAdminForOrg(orgId);
        SsoConfig config = ssoConfigRepository.findByOrganizationId(orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SSO_CONFIG_NOT_FOUND", "SSO is not configured for this organization"));
        return SsoConfigResponse.from(config);
    }

    @Transactional
    public SsoConfigResponse upsertConfig(UUID orgId, SsoConfigRequest request) {
        TenantPrincipal principal = requireAdminForOrg(orgId);

        String normalizedDomain = normalizeDomain(request.emailDomain());
        if (normalizedDomain.isBlank() || normalizedDomain.contains("@")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EMAIL_DOMAIN", "Invalid email domain");
        }

        Role defaultRole = request.defaultRole() != null ? request.defaultRole() : Role.ENGINEER;
        boolean enabled = request.enabled() != null ? request.enabled() : false;

        if (outboundUrlValidator != null) {
            outboundUrlValidator.validateRedirectSyntax(request.ssoLoginUrl(), "INVALID_SSO_URL");
            if (request.providerType() == SsoProviderType.OIDC) {
                String tokenUrl = blankToNull(request.tokenOrAcsUrl());
                if (tokenUrl != null) {
                    outboundUrlValidator.validate(tokenUrl, "INVALID_OIDC_TOKEN_URL");
                }
                String jwks = blankToNull(request.jwksOrCertPem());
                if (jwks != null && (jwks.startsWith("http://") || jwks.startsWith("https://"))) {
                    outboundUrlValidator.validate(jwks, "INVALID_OIDC_JWKS_URL");
                }
            }
        }

        if (enabled && isDomainUsedByOtherOrg(normalizedDomain, orgId)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "SSO_DOMAIN_CONFLICT",
                    "Another organization already has active SSO configured for domain '" + normalizedDomain + "'"
            );
        }

        Optional<SsoConfig> existingOpt = ssoConfigRepository.findByOrganizationId(orgId);
        SsoConfig saved;
        if (existingOpt.isPresent()) {
            SsoConfig existing = existingOpt.get();
            String encSecret = (request.clientSecret() != null && !request.clientSecret().isBlank())
                    ? encryptionService.encrypt(request.clientSecret().trim())
                    : null;
            existing.update(
                    request.providerType(),
                    normalizedDomain,
                    request.issuerUrl().trim(),
                    request.ssoLoginUrl().trim(),
                    blankToNull(request.tokenOrAcsUrl()),
                    blankToNull(request.jwksOrCertPem()),
                    blankToNull(request.clientId()),
                    encSecret,
                    defaultRole,
                    enabled
            );
            saved = ssoConfigRepository.save(existing);
        } else {
            String encSecret = (request.clientSecret() != null && !request.clientSecret().isBlank())
                    ? encryptionService.encrypt(request.clientSecret().trim())
                    : null;
            saved = ssoConfigRepository.save(new SsoConfig(
                    UUID.randomUUID(),
                    orgId,
                    request.providerType(),
                    normalizedDomain,
                    request.issuerUrl().trim(),
                    request.ssoLoginUrl().trim(),
                    blankToNull(request.tokenOrAcsUrl()),
                    blankToNull(request.jwksOrCertPem()),
                    blankToNull(request.clientId()),
                    encSecret,
                    defaultRole,
                    enabled
            ));
        }

        auditLogService.record(
                orgId,
                principal.userId(),
                "SSO_CONFIG_UPDATED",
                "SSO_CONFIG",
                saved.getId().toString(),
                toJson(Map.of(
                        "providerType", saved.getProviderType().name(),
                        "emailDomain", saved.getEmailDomain(),
                        "enabled", saved.isEnabled()
                ))
        );

        return SsoConfigResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public SsoDiscoveryResponse discover(String email) {
        if (email == null || !email.contains("@")) {
            return new SsoDiscoveryResponse(false, null, null, null);
        }
        String domain = email.substring(email.indexOf('@') + 1).trim().toLowerCase(Locale.ROOT);
        if (domain.isBlank()) {
            return new SsoDiscoveryResponse(false, null, null, null);
        }

        return findEnabledSsoDomain(domain)
                .flatMap(match -> organizationRepository.findById(match.organizationId())
                        .map(org -> new SsoDiscoveryResponse(
                                true,
                                match.providerType(),
                                org.getSlug(),
                                "/v1/auth/sso/" + match.providerType().name().toLowerCase(Locale.ROOT) + "/" + org.getSlug() + "/login"
                        )))
                .orElse(new SsoDiscoveryResponse(false, null, null, null));
    }

    @Transactional(readOnly = true)
    public String initiateOidcLogin(String orgSlug) {
        Organization org = organizationRepository.findBySlug(orgSlug)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found"));
        applyOrgContext(org.getId());
        SsoConfig config = ssoConfigRepository.findByOrganizationId(org.getId())
                .filter(c -> c.isEnabled() && c.getProviderType() == SsoProviderType.OIDC)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SSO_NOT_ENABLED", "OIDC SSO is not enabled for this organization"));

        String nonce = stateStore.generateNonce();
        String state = stateStore.createState(org.getSlug(), SsoProviderType.OIDC, nonce);
        String redirectUri = apiBaseUrl + "/v1/auth/sso/oidc/" + org.getSlug() + "/callback";

        return UriComponentsBuilder.fromUriString(config.getSsoLoginUrl().trim())
                .queryParam("response_type", "code")
                .queryParam("client_id", config.getClientId() != null ? config.getClientId() : "")
                .queryParam("redirect_uri", redirectUri)
                .queryParam("scope", "openid email profile")
                .queryParam("state", state)
                .queryParam("nonce", nonce)
                .build()
                .encode()
                .toUriString();
    }

    @Transactional
    public AuthResult handleOidcCallback(String orgSlug, String code, String state) {
        if (code == null || code.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OIDC_CODE_MISSING", "Authorization code is required");
        }
        StoredState storedState = stateStore.consumeState(state);
        if (storedState == null
                || storedState.providerType() != SsoProviderType.OIDC
                || !orgSlug.equals(storedState.orgSlug())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SSO_STATE", "Invalid or expired OIDC state parameter");
        }

        Organization org = organizationRepository.findBySlug(orgSlug)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found"));
        applyOrgContext(org.getId());
        SsoConfig config = ssoConfigRepository.findByOrganizationId(org.getId())
                .filter(c -> c.isEnabled() && c.getProviderType() == SsoProviderType.OIDC)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SSO_NOT_ENABLED", "OIDC SSO is not enabled for this organization"));

        String clientSecret = config.getClientSecretEnc() != null
                ? encryptionService.decrypt(config.getClientSecretEnc())
                : null;
        String redirectUri = apiBaseUrl + "/v1/auth/sso/oidc/" + org.getSlug() + "/callback";

        OidcUserIdentity identity = oidcValidator.exchangeAndValidate(
                config, code.trim(), redirectUri, clientSecret, storedState.nonce());

        enforceEmailDomainMatch(identity.email(), config.getEmailDomain());
        return jitProvisionAndIssueJwt(org, config, identity.email(), identity.fullName());
    }

    @Transactional(readOnly = true)
    public String initiateSamlLogin(String orgSlug) {
        Organization org = organizationRepository.findBySlug(orgSlug)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found"));
        applyOrgContext(org.getId());
        SsoConfig config = ssoConfigRepository.findByOrganizationId(org.getId())
                .filter(c -> c.isEnabled() && c.getProviderType() == SsoProviderType.SAML)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SSO_NOT_ENABLED", "SAML SSO is not enabled for this organization"));

        String relayState = stateStore.createState(org.getSlug(), SsoProviderType.SAML, "");
        String acsUrl = apiBaseUrl + "/v1/auth/sso/saml/" + org.getSlug() + "/acs";
        String samlRequest = samlValidator.buildDeflatedAuthnRequest(apiBaseUrl, acsUrl, config.getSsoLoginUrl().trim());

        return UriComponentsBuilder.fromUriString(config.getSsoLoginUrl().trim())
                .queryParam("SAMLRequest", samlRequest)
                .queryParam("RelayState", relayState)
                .build()
                .encode()
                .toUriString();
    }

    @Transactional
    public AuthResult handleSamlAcs(String orgSlug, String samlResponse, String relayState) {
        if (relayState != null && !relayState.isBlank()) {
            StoredState storedState = stateStore.consumeState(relayState);
            if (storedState == null
                    || storedState.providerType() != SsoProviderType.SAML
                    || !orgSlug.equals(storedState.orgSlug())) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_RELAY_STATE", "Invalid or expired SAML RelayState");
            }
        }

        Organization org = organizationRepository.findBySlug(orgSlug)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found"));
        applyOrgContext(org.getId());
        SsoConfig config = ssoConfigRepository.findByOrganizationId(org.getId())
                .filter(c -> c.isEnabled() && c.getProviderType() == SsoProviderType.SAML)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SSO_NOT_ENABLED", "SAML SSO is not enabled for this organization"));

        Set<String> allowedAudiences = new HashSet<>();
        allowedAudiences.add(apiBaseUrl);
        allowedAudiences.add(apiBaseUrl + "/v1/auth/sso/saml/" + org.getSlug() + "/acs");
        if (config.getClientId() != null && !config.getClientId().isBlank()) {
            allowedAudiences.add(config.getClientId().trim());
        }

        SamlUserIdentity identity = samlValidator.parseAndValidateResponse(config, samlResponse, allowedAudiences);
        enforceEmailDomainMatch(identity.email(), config.getEmailDomain());
        return jitProvisionAndIssueJwt(org, config, identity.email(), identity.fullName());
    }

    public String buildFrontendRedirectUrl(AuthResult authResult) {
        return UriComponentsBuilder.fromUriString(frontendUrl + "/login")
                .queryParam("ssoToken", authResult.accessToken())
                .build()
                .toUriString();
    }

    private AuthResult jitProvisionAndIssueJwt(Organization org, SsoConfig config, String email, String fullName) {
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        User user = userRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseGet(() -> {
                    byte[] randomBytes = new byte[32];
                    secureRandom.nextBytes(randomBytes);
                    String randomSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
                    return userRepository.save(new User(
                            UUID.randomUUID(),
                            normalizedEmail,
                            passwordEncoder.encode(randomSecret),
                            fullName
                    ));
                });

        if (!user.isActive()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "USER_DISABLED", "User account is disabled");
        }

        OrganizationMember membership = memberRepository
                .findByOrganizationIdAndUserId(org.getId(), user.getId())
                .orElseGet(() -> memberRepository.save(new OrganizationMember(
                        UUID.randomUUID(),
                        org.getId(),
                        user.getId(),
                        config.getDefaultRole()
                )));

        String jwt = jwtService.generateToken(user.getId(), org.getId(), user.getEmail(), membership.getRole());

        auditLogService.record(
                org.getId(),
                user.getId(),
                "SSO_LOGIN_SUCCESS",
                "USER",
                user.getId().toString(),
                toJson(Map.of(
                        "providerType", config.getProviderType().name(),
                        "email", user.getEmail(),
                        "role", membership.getRole().name()
                ))
        );

        return new AuthResult(
                jwt,
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                org.getId(),
                org.getName(),
                membership.getRole()
        );
    }

    private static void enforceEmailDomainMatch(String email, String expectedDomain) {
        int at = email.indexOf('@');
        if (at < 0 || at == email.length() - 1) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SSO_DOMAIN_MISMATCH", "Authenticated email is invalid");
        }
        String actualDomain = email.substring(at + 1).trim().toLowerCase(Locale.ROOT);
        String expected = normalizeDomain(expectedDomain);
        if (!actualDomain.equals(expected)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "SSO_DOMAIN_MISMATCH",
                    "Email domain '" + actualDomain + "' is not authorized for organization SSO domain '" + expected + "'");
        }
    }

    private TenantPrincipal requireAdminForOrg(UUID orgId) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || principal.organizationId() == null || principal.userId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        if (!orgId.equals(principal.organizationId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found");
        }
        if (!principal.role().canManageOrganization()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only OWNER or ADMIN can manage SSO configuration");
        }
        return principal;
    }

    private static String normalizeDomain(String domain) {
        if (domain == null) {
            return "";
        }
        String d = domain.trim().toLowerCase(Locale.ROOT);
        while (d.startsWith("@")) {
            d = d.substring(1);
        }
        return d;
    }

    private static String blankToNull(String val) {
        return (val != null && !val.isBlank()) ? val.trim() : null;
    }

    private static String trimTrailingSlash(String url) {
        String s = url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private void applyOrgContext(UUID orgId) {
        if (rlsContextHelper != null) {
            rlsContextHelper.applyOrgContext(orgId);
        }
    }

    private boolean isDomainUsedByOtherOrg(String normalizedDomain, UUID currentOrgId) {
        if (rlsContextHelper != null && rlsContextHelper.isPostgres() && entityManager != null) {
            return findEnabledSsoDomain(normalizedDomain)
                    .map(match -> !currentOrgId.equals(match.organizationId()))
                    .orElse(false);
        }
        return ssoConfigRepository.existsByEmailDomainIgnoreCaseAndEnabledTrueAndOrganizationIdNot(normalizedDomain, currentOrgId);
    }

    private Optional<SsoDomainMatch> findEnabledSsoDomain(String domain) {
        if (rlsContextHelper != null && rlsContextHelper.isPostgres() && entityManager != null) {
            @SuppressWarnings("unchecked")
            List<Object[]> rows = entityManager.createNativeQuery(
                            "SELECT organization_id, provider_type, email_domain FROM public.lookup_enabled_sso_by_domain(:domain)")
                    .setParameter("domain", domain)
                    .getResultList();
            if (rows.isEmpty()) {
                return Optional.empty();
            }
            Object[] row = rows.getFirst();
            UUID orgId = row[0] instanceof UUID u ? u : UUID.fromString(String.valueOf(row[0]));
            SsoProviderType provider = SsoProviderType.valueOf(String.valueOf(row[1]));
            return Optional.of(new SsoDomainMatch(orgId, provider));
        }
        return ssoConfigRepository.findByEmailDomainIgnoreCaseAndEnabledTrue(domain)
                .map(cfg -> new SsoDomainMatch(cfg.getOrganizationId(), cfg.getProviderType()));
    }

    private record SsoDomainMatch(UUID organizationId, SsoProviderType providerType) {
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }
}

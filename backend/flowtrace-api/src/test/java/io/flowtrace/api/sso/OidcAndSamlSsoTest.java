package io.flowtrace.api.sso;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import io.flowtrace.api.domain.AuditLog;
import io.flowtrace.api.domain.Organization;
import io.flowtrace.api.domain.OrganizationMember;
import io.flowtrace.api.domain.User;
import io.flowtrace.api.repository.AuditLogRepository;
import io.flowtrace.api.repository.OrganizationMemberRepository;
import io.flowtrace.api.repository.OrganizationRepository;
import io.flowtrace.api.repository.UserRepository;
import io.flowtrace.api.security.JwtService;
import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.crypto.dsig.*;
import javax.xml.crypto.dsig.dom.DOMSignContext;
import javax.xml.crypto.dsig.keyinfo.KeyInfo;
import javax.xml.crypto.dsig.keyinfo.KeyInfoFactory;
import javax.xml.crypto.dsig.keyinfo.X509Data;
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec;
import javax.xml.crypto.dsig.spec.TransformParameterSpec;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OidcAndSamlSsoTest {

    private static HttpServer oidcIdpServer;
    private static String oidcBaseUrl;
    private static RSAKey rsaJwk;
    private static KeyPair samlKeyPair;
    private static X509Certificate samlCert;
    private static String samlCertPem;

    private static volatile String nextOidcEmail = "jane.doe@acme-oidc.com";
    private static volatile String nextOidcNonce = "";
    private static volatile String nextOidcIssuer = "";
    private static volatile boolean omitOidcExp = false;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OrganizationRepository organizationRepository;

    @Autowired
    private SsoConfigRepository ssoConfigRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrganizationMemberRepository memberRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeAll
    static void setupIdps() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);

        // OIDC RSA Key + Local HTTP IdP Stub
        KeyPair oidcKp = kpg.generateKeyPair();
        rsaJwk = new RSAKey.Builder((RSAPublicKey) oidcKp.getPublic())
                .privateKey((RSAPrivateKey) oidcKp.getPrivate())
                .keyID("oidc-test-key-1")
                .build();

        oidcIdpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        oidcIdpServer.createContext("/.well-known/jwks.json", exchange -> {
            String jwks = new JWKSet(rsaJwk.toPublicJWK()).toString();
            byte[] bytes = jwks.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        oidcIdpServer.createContext("/oauth/token", exchange -> {
            try {
                JWTClaimsSet.Builder claimsBuilder = new JWTClaimsSet.Builder()
                        .issuer(nextOidcIssuer)
                        .subject("oidc-sub-123")
                        .audience("flowtrace-client-1")
                        .issueTime(new Date())
                        .claim("email", nextOidcEmail)
                        .claim("name", "Jane OIDC")
                        .claim("nonce", nextOidcNonce);
                if (!omitOidcExp) {
                    claimsBuilder.expirationTime(Date.from(Instant.now().plusSeconds(300)));
                }
                JWTClaimsSet claims = claimsBuilder.build();
                SignedJWT signedJwt = new SignedJWT(
                        new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("oidc-test-key-1").build(),
                        claims);
                signedJwt.sign(new RSASSASigner(rsaJwk));
                String body = "{\"access_token\":\"stub-at\",\"id_token\":\"" + signedJwt.serialize() + "\",\"token_type\":\"Bearer\"}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            } catch (Exception ex) {
                exchange.sendResponseHeaders(500, 0);
                exchange.close();
            }
        });
        oidcIdpServer.start();
        oidcBaseUrl = "http://127.0.0.1:" + oidcIdpServer.getAddress().getPort();
        nextOidcIssuer = oidcBaseUrl;

        // SAML KeyPair + Self-Signed X.509 Certificate
        samlKeyPair = kpg.generateKeyPair();
        samlCert = generateSelfSignedCertificate(samlKeyPair, "CN=FlowTrace Test SAML IdP");
        samlCertPem = "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(samlCert.getEncoded())
                + "\n-----END CERTIFICATE-----";
    }

    @AfterAll
    static void tearDownIdps() {
        if (oidcIdpServer != null) {
            oidcIdpServer.stop(0);
        }
    }

    @Test
    void shouldConfigureOidcDiscoverLoginCallbackWithJitAndRejectBadDomainOrReplayedState() throws Exception {
        TenantAuth owner = registerTenant("oidc-owner-" + UUID.randomUUID() + "@acme-oidc.com", "Acme OIDC");
        Organization org = organizationRepository.findById(owner.orgId()).orElseThrow();

        // ENGINEER cannot configure SSO (403)
        User eng = userRepository.save(new User(UUID.randomUUID(), "eng-" + UUID.randomUUID() + "@acme-oidc.com",
                passwordEncoder.encode("StrongPassword123!"), "Eng"));
        memberRepository.save(new OrganizationMember(UUID.randomUUID(), owner.orgId(), eng.getId(), Role.ENGINEER));
        String engToken = jwtService.generateToken(eng.getId(), owner.orgId(), eng.getEmail(), Role.ENGINEER);

        mockMvc.perform(put("/v1/orgs/" + owner.orgId() + "/sso")
                        .header("Authorization", "Bearer " + engToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "providerType": "OIDC",
                                  "emailDomain": "acme-oidc.com",
                                  "issuerUrl": "%s",
                                  "ssoLoginUrl": "%s/oauth/authorize",
                                  "tokenOrAcsUrl": "%s/oauth/token",
                                  "jwksOrCertPem": "%s/.well-known/jwks.json",
                                  "clientId": "flowtrace-client-1",
                                  "clientSecret": "super-secret-oidc",
                                  "defaultRole": "ENGINEER",
                                  "enabled": true
                                }
                                """.formatted(oidcBaseUrl, oidcBaseUrl, oidcBaseUrl, oidcBaseUrl)))
                .andExpect(status().isForbidden());

        // OWNER configures OIDC SSO
        mockMvc.perform(put("/v1/orgs/" + owner.orgId() + "/sso")
                        .header("Authorization", "Bearer " + owner.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "providerType": "OIDC",
                                  "emailDomain": "acme-oidc.com",
                                  "issuerUrl": "%s",
                                  "ssoLoginUrl": "%s/oauth/authorize",
                                  "tokenOrAcsUrl": "%s/oauth/token",
                                  "jwksOrCertPem": "%s/.well-known/jwks.json",
                                  "clientId": "flowtrace-client-1",
                                  "clientSecret": "super-secret-oidc",
                                  "defaultRole": "ENGINEER",
                                  "enabled": true
                                }
                                """.formatted(oidcBaseUrl, oidcBaseUrl, oidcBaseUrl, oidcBaseUrl)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clientSecret").doesNotExist())
                .andExpect(jsonPath("$.enabled").value(true));

        SsoConfig saved = ssoConfigRepository.findByOrganizationId(owner.orgId()).orElseThrow();
        assertThat(saved.getClientSecretEnc()).startsWith("enc:v1:");
        assertThat(saved.getClientSecretEnc()).doesNotContain("super-secret-oidc");

        // GET /v1/orgs/{orgId}/sso never exposes clientSecret
        MvcResult getSsoRes = mockMvc.perform(get("/v1/orgs/" + owner.orgId() + "/sso")
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(getSsoRes.getResponse().getContentAsString()).doesNotContain("super-secret-oidc", "enc:v1:");

        // Public discovery matches email domain
        mockMvc.perform(get("/v1/auth/sso/discover").param("email", "newuser@acme-oidc.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.providerType").value("OIDC"))
                .andExpect(jsonPath("$.organizationSlug").value(org.getSlug()))
                .andExpect(jsonPath("$.loginUrl").value("/v1/auth/sso/oidc/" + org.getSlug() + "/login"));

        // Unknown domain returns enabled=false
        mockMvc.perform(get("/v1/auth/sso/discover").param("email", "user@unknown-domain.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        // 1. OIDC Login Redirect -> extracts state and nonce
        MvcResult loginRedirect = mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/login"))
                .andExpect(status().isFound())
                .andReturn();
        String location = loginRedirect.getResponse().getHeader("Location");
        assertThat(location).isNotNull();
        var params = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
        String state = params.getFirst("state");
        String nonce = params.getFirst("nonce");
        assertThat(state).isNotBlank();
        assertThat(nonce).isNotBlank();

        nextOidcIssuer = oidcBaseUrl;
        nextOidcNonce = nonce;
        nextOidcEmail = "jit-engineer@acme-oidc.com";

        // 2. OIDC Callback -> validates JWKS + nonce + domain -> JIT provisions user & returns FlowTrace JWT
        MvcResult callbackRes = mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/callback")
                        .param("code", "auth-code-1")
                        .param("state", state))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("jit-engineer@acme-oidc.com"))
                .andExpect(jsonPath("$.role").value("ENGINEER"))
                .andReturn();

        String issuedJwt = objectMapper.readTree(callbackRes.getResponse().getContentAsString()).get("accessToken").asText();
        TenantPrincipal parsedPrincipal = jwtService.parseToken(issuedJwt);
        assertThat(parsedPrincipal.organizationId()).isEqualTo(owner.orgId());
        assertThat(parsedPrincipal.email()).isEqualTo("jit-engineer@acme-oidc.com");

        // 3. Replaying same state must fail (401)
        mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/callback")
                        .param("code", "auth-code-1")
                        .param("state", state))
                .andExpect(status().isUnauthorized());

        // 4. Email domain mismatch must fail (403)
        MvcResult loginRedirect2 = mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/login"))
                .andExpect(status().isFound())
                .andReturn();
        var params2 = UriComponentsBuilder.fromUriString(loginRedirect2.getResponse().getHeader("Location")).build().getQueryParams();
        nextOidcNonce = params2.getFirst("nonce");
        nextOidcEmail = "attacker@evil-domain.com";

        mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/callback")
                        .param("code", "auth-code-2")
                        .param("state", params2.getFirst("state")))
                .andExpect(status().isForbidden());

        // 5. Browser Accept: text/html redirects to frontendUrl/login?ssoToken=...
        MvcResult loginRedirect3 = mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/login"))
                .andExpect(status().isFound())
                .andReturn();
        var params3 = UriComponentsBuilder.fromUriString(loginRedirect3.getResponse().getHeader("Location")).build().getQueryParams();
        nextOidcNonce = params3.getFirst("nonce");
        nextOidcEmail = "browser-user@acme-oidc.com";

        MvcResult browserCallback = mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/callback")
                        .header("Accept", "text/html,application/xhtml+xml")
                        .param("code", "auth-code-3")
                        .param("state", params3.getFirst("state")))
                .andExpect(status().isFound())
                .andReturn();
        String redirectLocation = browserCallback.getResponse().getHeader("Location");
        assertThat(redirectLocation).startsWith("http://localhost:5173/login?ssoToken=");
        String redirectedToken = UriComponentsBuilder.fromUriString(redirectLocation).build().getQueryParams().getFirst("ssoToken");
        assertThat(jwtService.parseToken(redirectedToken).email()).isEqualTo("browser-user@acme-oidc.com");

        // 6. OIDC ID token missing exp claim must be rejected (401)
        MvcResult loginRedirect4 = mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/login"))
                .andExpect(status().isFound())
                .andReturn();
        var params4 = UriComponentsBuilder.fromUriString(loginRedirect4.getResponse().getHeader("Location")).build().getQueryParams();
        nextOidcNonce = params4.getFirst("nonce");
        nextOidcEmail = "noexp@acme-oidc.com";
        omitOidcExp = true;
        try {
            mockMvc.perform(get("/v1/auth/sso/oidc/" + org.getSlug() + "/callback")
                            .param("code", "auth-code-4")
                            .param("state", params4.getFirst("state")))
                    .andExpect(status().isUnauthorized());
        } finally {
            omitOidcExp = false;
        }

        // 7. Duplicate enabled emailDomain across another org must be rejected (409 Conflict)
        TenantAuth otherOrg = registerTenant("other-owner-" + UUID.randomUUID() + "@other.io", "Other Org");
        mockMvc.perform(put("/v1/orgs/" + otherOrg.orgId() + "/sso")
                        .header("Authorization", "Bearer " + otherOrg.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "providerType": "OIDC",
                                  "emailDomain": "ACME-OIDC.COM",
                                  "issuerUrl": "%s",
                                  "ssoLoginUrl": "%s/oauth/authorize",
                                  "tokenOrAcsUrl": "%s/oauth/token",
                                  "jwksOrCertPem": "%s/.well-known/jwks.json",
                                  "clientId": "flowtrace-client-2",
                                  "enabled": true
                                }
                                """.formatted(oidcBaseUrl, oidcBaseUrl, oidcBaseUrl, oidcBaseUrl)))
                .andExpect(status().isConflict());

        List<AuditLog> logs = auditLogRepository
                .findByOrganizationIdOrderByCreatedAtDesc(owner.orgId(), PageRequest.of(0, 20))
                .getContent();
        assertThat(logs).extracting(AuditLog::getAction)
                .contains("SSO_CONFIG_UPDATED", "SSO_LOGIN_SUCCESS");
    }

    @Test
    void shouldValidateSignedSamlAssertionAndBlockXxeXswExpiredAndWrongDomain() throws Exception {
        TenantAuth owner = registerTenant("saml-owner-" + UUID.randomUUID() + "@acme-saml.com", "Acme SAML");
        Organization org = organizationRepository.findById(owner.orgId()).orElseThrow();

        mockMvc.perform(put("/v1/orgs/" + owner.orgId() + "/sso")
                        .header("Authorization", "Bearer " + owner.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "providerType", "SAML",
                                "emailDomain", "acme-saml.com",
                                "issuerUrl", "https://idp.acme-saml.com/saml/metadata",
                                "ssoLoginUrl", "https://idp.acme-saml.com/saml/sso",
                                "jwksOrCertPem", samlCertPem,
                                "clientId", "http://localhost:8080",
                                "defaultRole", "QA_VIEWER",
                                "enabled", true
                        ))))
                .andExpect(status().isOk());

        // 1. SAML Login redirect emits deflated SAMLRequest + RelayState
        MvcResult loginRes = mockMvc.perform(get("/v1/auth/sso/saml/" + org.getSlug() + "/login"))
                .andExpect(status().isFound())
                .andReturn();
        var samlParams = UriComponentsBuilder.fromUriString(loginRes.getResponse().getHeader("Location")).build().getQueryParams();
        String relayState = samlParams.getFirst("RelayState");
        assertThat(samlParams.getFirst("SAMLRequest")).isNotBlank();
        assertThat(relayState).isNotBlank();

        // 2. Valid signed SAMLResponse JIT-provisions user and returns JWT
        String validSamlB64 = buildSignedSamlResponse(
                "https://idp.acme-saml.com/saml/metadata",
                "http://localhost:8080",
                "qa-sso@acme-saml.com",
                Instant.now().minusSeconds(30),
                Instant.now().plusSeconds(300)
        );
        MvcResult acsRes = mockMvc.perform(post("/v1/auth/sso/saml/" + org.getSlug() + "/acs")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("SAMLResponse", validSamlB64)
                        .param("RelayState", relayState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("qa-sso@acme-saml.com"))
                .andExpect(jsonPath("$.role").value("QA_VIEWER"))
                .andReturn();
        String samlJwt = objectMapper.readTree(acsRes.getResponse().getContentAsString()).get("accessToken").asText();
        assertThat(jwtService.parseToken(samlJwt).organizationId()).isEqualTo(owner.orgId());

        // 3. XXE DOCTYPE injection must be rejected (400)
        String xxeXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <samlp:Response xmlns:samlp="urn:oasis:names:tc:SAML:2.0:protocol" ID="_r1" Version="2.0" IssueInstant="2026-01-01T00:00:00Z">
                  <saml:Assertion xmlns:saml="urn:oasis:names:tc:SAML:2.0:assertion" ID="_a1">&xxe;</saml:Assertion>
                </samlp:Response>
                """;
        mockMvc.perform(post("/v1/auth/sso/saml/" + org.getSlug() + "/acs")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("SAMLResponse", Base64.getEncoder().encodeToString(xxeXml.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isBadRequest());

        // 4. XSW Attack: unsigned evil Assertion prepended alongside signed Assertion -> rejected (401)
        String xswSamlB64 = buildXswWrappedSamlResponse(
                "https://idp.acme-saml.com/saml/metadata",
                "http://localhost:8080",
                "victim@acme-saml.com",
                "admin-hijack@acme-saml.com"
        );
        mockMvc.perform(post("/v1/auth/sso/saml/" + org.getSlug() + "/acs")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("SAMLResponse", xswSamlB64))
                .andExpect(status().isUnauthorized());

        // 5. Expired Assertion -> rejected (401)
        String expiredSamlB64 = buildSignedSamlResponse(
                "https://idp.acme-saml.com/saml/metadata",
                "http://localhost:8080",
                "qa-sso@acme-saml.com",
                Instant.now().minusSeconds(600),
                Instant.now().minusSeconds(120)
        );
        mockMvc.perform(post("/v1/auth/sso/saml/" + org.getSlug() + "/acs")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("SAMLResponse", expiredSamlB64))
                .andExpect(status().isUnauthorized());

        // 6. Wrong email domain -> rejected (403)
        String wrongDomainSamlB64 = buildSignedSamlResponse(
                "https://idp.acme-saml.com/saml/metadata",
                "http://localhost:8080",
                "intruder@evil.com",
                Instant.now().minusSeconds(30),
                Instant.now().plusSeconds(300)
        );
        mockMvc.perform(post("/v1/auth/sso/saml/" + org.getSlug() + "/acs")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("SAMLResponse", wrongDomainSamlB64))
                .andExpect(status().isForbidden());
    }

    private String buildSignedSamlResponse(
            String issuer,
            String audience,
            String email,
            Instant notBefore,
            Instant notOnOrAfter) throws Exception {

        String responseId = "_resp_" + UUID.randomUUID().toString().replace("-", "");
        String assertionId = "_assert_" + UUID.randomUUID().toString().replace("-", "");
        String nowStr = Instant.now().toString();

        String unsignedXml = """
                <samlp:Response xmlns:samlp="urn:oasis:names:tc:SAML:2.0:protocol"
                    xmlns:saml="urn:oasis:names:tc:SAML:2.0:assertion"
                    ID="%s"
                    Version="2.0"
                    IssueInstant="%s">
                  <saml:Issuer>%s</saml:Issuer>
                  <samlp:Status>
                    <samlp:StatusCode Value="urn:oasis:names:tc:SAML:2.0:status:Success"/>
                  </samlp:Status>
                  <saml:Assertion ID="%s" Version="2.0" IssueInstant="%s">
                    <saml:Issuer>%s</saml:Issuer>
                    <saml:Subject>
                      <saml:NameID Format="urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress">%s</saml:NameID>
                    </saml:Subject>
                    <saml:Conditions NotBefore="%s" NotOnOrAfter="%s">
                      <saml:AudienceRestriction>
                        <saml:Audience>%s</saml:Audience>
                      </saml:AudienceRestriction>
                    </saml:Conditions>
                    <saml:AttributeStatement>
                      <saml:Attribute Name="email">
                        <saml:AttributeValue>%s</saml:AttributeValue>
                      </saml:Attribute>
                    </saml:AttributeStatement>
                  </saml:Assertion>
                </samlp:Response>
                """.formatted(
                responseId, nowStr, issuer,
                assertionId, nowStr, issuer, email,
                notBefore.toString(), notOnOrAfter.toString(), audience, email
        );

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(unsignedXml.getBytes(StandardCharsets.UTF_8)));

        Element assertionEl = (Element) doc.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Assertion").item(0);
        assertionEl.setIdAttribute("ID", true);

        signElement(doc, assertionEl, "#" + assertionId);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(doc), new StreamResult(baos));
        return Base64.getEncoder().encodeToString(baos.toByteArray());
    }

    private String buildXswWrappedSamlResponse(
            String issuer,
            String audience,
            String signedEmail,
            String evilEmail) throws Exception {

        String signedB64 = buildSignedSamlResponse(
                issuer, audience, signedEmail,
                Instant.now().minusSeconds(30), Instant.now().plusSeconds(300));
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(Base64.getDecoder().decode(signedB64)));

        // Prepend an unsigned evil Assertion before the signed Assertion (XSW attack)
        Element evilAssertion = doc.createElementNS("urn:oasis:names:tc:SAML:2.0:assertion", "saml:Assertion");
        evilAssertion.setAttribute("ID", "_evil_" + UUID.randomUUID().toString().replace("-", ""));
        evilAssertion.setAttribute("Version", "2.0");
        evilAssertion.setAttribute("IssueInstant", Instant.now().toString());
        Element evilSubject = doc.createElementNS("urn:oasis:names:tc:SAML:2.0:assertion", "saml:Subject");
        Element evilNameId = doc.createElementNS("urn:oasis:names:tc:SAML:2.0:assertion", "saml:NameID");
        evilNameId.setTextContent(evilEmail);
        evilSubject.appendChild(evilNameId);
        evilAssertion.appendChild(evilSubject);

        Element root = doc.getDocumentElement();
        Element realAssertion = (Element) root.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Assertion").item(0);
        root.insertBefore(evilAssertion, realAssertion);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(doc), new StreamResult(baos));
        return Base64.getEncoder().encodeToString(baos.toByteArray());
    }

    private static void signElement(Document doc, Element targetElement, String referenceUri) throws Exception {
        XMLSignatureFactory fac = XMLSignatureFactory.getInstance("DOM");
        Reference ref = fac.newReference(
                referenceUri,
                fac.newDigestMethod(DigestMethod.SHA256, null),
                List.of(
                        fac.newTransform(Transform.ENVELOPED, (TransformParameterSpec) null),
                        fac.newTransform(CanonicalizationMethod.EXCLUSIVE, (TransformParameterSpec) null)
                ),
                null,
                null
        );
        SignedInfo si = fac.newSignedInfo(
                fac.newCanonicalizationMethod(CanonicalizationMethod.EXCLUSIVE, (C14NMethodParameterSpec) null),
                fac.newSignatureMethod(SignatureMethod.RSA_SHA256, null),
                List.of(ref)
        );
        KeyInfoFactory kif = fac.getKeyInfoFactory();
        X509Data x509Data = kif.newX509Data(List.of(samlCert));
        KeyInfo ki = kif.newKeyInfo(List.of(x509Data));

        DOMSignContext dsc = new DOMSignContext(samlKeyPair.getPrivate(), targetElement);
        XMLSignature signature = fac.newXMLSignature(si, ki);
        signature.sign(dsc);
    }

    private static X509Certificate generateSelfSignedCertificate(KeyPair kp, String cn) throws Exception {
        // Minimal pure-Java ASN.1 DER X.509 v3 self-signed certificate (SHA256withRSA)
        byte[] serial = derInteger(BigInteger.valueOf(System.currentTimeMillis()));
        byte[] sigAlg = derSequence(concat(derOid("1.2.840.113549.1.1.11"), new byte[]{0x05, 0x00})); // sha256WithRSAEncryption
        String cnName = cn.replace("CN=", "");
        byte[] name = derSequence(derSet(derSequence(concat(derOid("2.5.4.3"), derUtf8(cnName)))));
        byte[] validity = derSequence(concat(derUtcTime("250101000000Z"), derUtcTime("350101000000Z")));
        byte[] spki = kp.getPublic().getEncoded();

        byte[] tbsCert = derSequence(concat(
                derTagged(0, derInteger(BigInteger.valueOf(2))), // v3
                serial,
                sigAlg,
                name,
                validity,
                name,
                spki
        ));

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign((PrivateKey) kp.getPrivate());
        sig.update(tbsCert);
        byte[] sigBytes = sig.sign();

        byte[] certDer = derSequence(concat(tbsCert, sigAlg, derBitString(sigBytes)));
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));
    }

    private static byte[] derSequence(byte[] content) { return derWrap(0x30, content); }
    private static byte[] derSet(byte[] content) { return derWrap(0x31, content); }
    private static byte[] derTagged(int tag, byte[] content) { return derWrap(0xA0 | tag, content); }
    private static byte[] derInteger(BigInteger val) { return derWrap(0x02, val.toByteArray()); }
    private static byte[] derUtf8(String s) { return derWrap(0x0C, s.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] derUtcTime(String s) { return derWrap(0x17, s.getBytes(StandardCharsets.US_ASCII)); }
    private static byte[] derBitString(byte[] bytes) {
        byte[] content = new byte[bytes.length + 1];
        content[0] = 0;
        System.arraycopy(bytes, 0, content, 1, bytes.length);
        return derWrap(0x03, content);
    }
    private static byte[] derOid(String oid) {
        String[] parts = oid.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            int v = Integer.parseInt(parts[i]);
            if (v == 0) { out.write(0); continue; }
            List<Integer> enc = new ArrayList<>();
            while (v > 0) { enc.add(v & 0x7F); v >>>= 7; }
            for (int j = enc.size() - 1; j >= 0; j--) {
                out.write(enc.get(j) | (j > 0 ? 0x80 : 0));
            }
        }
        return derWrap(0x06, out.toByteArray());
    }
    private static byte[] derWrap(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else {
            byte[] lenBytes = BigInteger.valueOf(len).toByteArray();
            int start = (lenBytes[0] == 0) ? 1 : 0;
            int count = lenBytes.length - start;
            out.write(0x80 | count);
            out.write(lenBytes, start, count);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }
    private static byte[] concat(byte[]... arrays) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] a : arrays) out.writeBytes(a);
        return out.toByteArray();
    }

    private TenantAuth registerTenant(String email, String orgName) throws Exception {
        MvcResult res = mockMvc.perform(post("/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "StrongPassword123!",
                                  "fullName": "Owner",
                                  "organizationName": "%s"
                                }
                                """.formatted(email, orgName)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        return new TenantAuth(
                json.get("accessToken").asText(),
                UUID.fromString(json.get("organizationId").asText())
        );
    }

    private record TenantAuth(String token, UUID orgId) {
    }
}

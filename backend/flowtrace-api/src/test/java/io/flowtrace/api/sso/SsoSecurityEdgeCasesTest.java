package io.flowtrace.api.sso;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.PlainHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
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
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.security.Role;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.client.RestClient;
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
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SsoSecurityEdgeCasesTest {

    private static HttpServer oidcServer;
    private static String oidcBaseUrl;
    private static RSAKey rsaJwk;
    private static KeyPair samlKeyPair;
    private static X509Certificate samlCert;
    private static String samlCertPem;
    private static volatile String nextIdToken;

    @BeforeAll
    static void initCryptoAndStubs() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair oidcKp = kpg.generateKeyPair();
        rsaJwk = new RSAKey.Builder((RSAPublicKey) oidcKp.getPublic())
                .privateKey((RSAPrivateKey) oidcKp.getPrivate())
                .keyID("kid-1")
                .build();

        oidcServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        oidcServer.createContext("/jwks.json", ex -> {
            byte[] b = new JWKSet(rsaJwk.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        oidcServer.createContext("/token", ex -> {
            byte[] b = ("{\"id_token\":\"" + nextIdToken + "\"}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        oidcServer.start();
        oidcBaseUrl = "http://127.0.0.1:" + oidcServer.getAddress().getPort();

        samlKeyPair = kpg.generateKeyPair();
        samlCert = generateSelfSignedCert(samlKeyPair);
        samlCertPem = "-----BEGIN CERTIFICATE-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(samlCert.getEncoded())
                + "\n-----END CERTIFICATE-----";
    }

    @AfterAll
    static void stopServer() {
        if (oidcServer != null) {
            oidcServer.stop(0);
        }
    }

    @Test
    void samlValidatorRejectsWrappedAssertionXswMultipleAssertionsDetachedSignatureDuplicateIdAndXxe() throws Exception {
        SamlSsoValidator validator = new SamlSsoValidator();
        SsoConfig cfg = new SsoConfig(
                UUID.randomUUID(), UUID.randomUUID(), SsoProviderType.SAML,
                "acme.com", "https://idp.acme.com", "https://idp.acme.com/sso",
                null, samlCertPem, "sp-acme", null, Role.ENGINEER, true
        );
        Set<String> audiences = Set.of("sp-acme");

        // 1. Unsigned <Response> with signed <Assertion> wrapped inside <samlp:Extensions> (XSW3/XSW4)
        String baseSignedB64 = buildSignedSamlResponse("https://idp.acme.com", "sp-acme", "alice@acme.com");
        Document wrappedDoc = parseDom(Base64.getDecoder().decode(baseSignedB64));
        Element root = wrappedDoc.getDocumentElement();
        Element realAssertion = (Element) root.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Assertion").item(0);
        Element extensions = wrappedDoc.createElementNS("urn:oasis:names:tc:SAML:2.0:protocol", "samlp:Extensions");
        root.removeChild(realAssertion);
        extensions.appendChild(realAssertion);
        root.appendChild(extensions);
        // Add unsigned evil assertion as direct child
        Element evilAssertion = wrappedDoc.createElementNS("urn:oasis:names:tc:SAML:2.0:assertion", "saml:Assertion");
        evilAssertion.setAttribute("ID", "_evil_direct");
        Element evilSubject = wrappedDoc.createElementNS("urn:oasis:names:tc:SAML:2.0:assertion", "saml:Subject");
        Element evilName = wrappedDoc.createElementNS("urn:oasis:names:tc:SAML:2.0:assertion", "saml:NameID");
        evilName.setTextContent("admin@acme.com");
        evilSubject.appendChild(evilName);
        evilAssertion.appendChild(evilSubject);
        root.appendChild(evilAssertion);

        String wrappedXswB64 = toBase64(wrappedDoc);
        assertThatThrownBy(() -> validator.parseAndValidateResponse(cfg, wrappedXswB64, audiences))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("SAML_XSW_DETECTED"));

        // 2. Multiple direct <Assertion> elements (2 signed assertions)
        Document twoSignedDoc = parseDom(Base64.getDecoder().decode(baseSignedB64));
        Document secondSignedDoc = parseDom(Base64.getDecoder().decode(
                buildSignedSamlResponse("https://idp.acme.com", "sp-acme", "bob@acme.com")));
        Element secondAssertion = (Element) twoSignedDoc.importNode(
                secondSignedDoc.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Assertion").item(0), true);
        twoSignedDoc.getDocumentElement().appendChild(secondAssertion);
        String twoAssertionsB64 = toBase64(twoSignedDoc);
        assertThatThrownBy(() -> validator.parseAndValidateResponse(cfg, twoAssertionsB64, audiences))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("SAML_XSW_DETECTED"));

        // 3. Detached signature (Signature moved from inside <Assertion> to sibling under <Response>)
        Document detachedDoc = parseDom(Base64.getDecoder().decode(baseSignedB64));
        Element assertionEl = (Element) detachedDoc.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Assertion").item(0);
        Element sigEl = (Element) assertionEl.getElementsByTagNameNS("http://www.w3.org/2000/09/xmldsig#", "Signature").item(0);
        assertionEl.removeChild(sigEl);
        detachedDoc.getDocumentElement().appendChild(sigEl);
        String detachedB64 = toBase64(detachedDoc);
        assertThatThrownBy(() -> validator.parseAndValidateResponse(cfg, detachedB64, audiences))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("SAML_SIGNATURE_INVALID"));

        // 4. Duplicate XML ID attribute
        Document dupIdDoc = parseDom(Base64.getDecoder().decode(baseSignedB64));
        Element signedAssert = (Element) dupIdDoc.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Assertion").item(0);
        String sameId = signedAssert.getAttribute("ID");
        Element dupAssert = dupIdDoc.createElementNS("urn:oasis:names:tc:SAML:2.0:assertion", "saml:Assertion");
        dupAssert.setAttribute("ID", sameId);
        dupIdDoc.getDocumentElement().appendChild(dupAssert);
        String dupIdB64 = toBase64(dupIdDoc);
        assertThatThrownBy(() -> validator.parseAndValidateResponse(cfg, dupIdB64, audiences))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("SAML_DUPLICATE_ID"));

        // 5. XXE DOCTYPE payload
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<samlp:Response xmlns:samlp=\"urn:oasis:names:tc:SAML:2.0:protocol\"/>";
        String xxeB64 = Base64.getEncoder().encodeToString(xxe.getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> validator.parseAndValidateResponse(cfg, xxeB64, audiences))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("INVALID_SAML_XML"));
    }

    @Test
    void oidcAndSamlEnforceStateNonceAlgAndStrictEmailDomainMatching() throws Exception {
        ObjectMapper om = new ObjectMapper().registerModule(new JavaTimeModule());
        @SuppressWarnings("unchecked")
        ObjectProvider<StringRedisTemplate> emptyRedis = mock(ObjectProvider.class);
        when(emptyRedis.getIfAvailable()).thenReturn(null);
        SsoStateStore stateStore = new SsoStateStore(emptyRedis, om);

        OrganizationRepository orgRepo = mock(OrganizationRepository.class);
        SsoConfigRepository cfgRepo = mock(SsoConfigRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        OrganizationMemberRepository memberRepo = mock(OrganizationMemberRepository.class);
        AuditLogService auditLogService = mock(AuditLogService.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = new JwtService("test-jwt-secret-key-at-least-32-bytes-long-2026", 3600L);
        SecretsEncryptionService crypto = new SecretsEncryptionService("test-master-key-at-least-32-bytes-long-2026");

        UUID orgAId = UUID.randomUUID();
        UUID orgBId = UUID.randomUUID();
        Organization orgA = new Organization(orgAId, "Acme", "acme");
        Organization orgB = new Organization(orgBId, "Beta", "beta");

        SsoConfig oidcCfg = new SsoConfig(
                UUID.randomUUID(), orgAId, SsoProviderType.OIDC,
                "acme.com", oidcBaseUrl, oidcBaseUrl + "/auth", oidcBaseUrl + "/token",
                oidcBaseUrl + "/jwks.json", "client-acme", crypto.encrypt("secret"), Role.ENGINEER, true
        );
        SsoConfig samlCfg = new SsoConfig(
                UUID.randomUUID(), orgBId, SsoProviderType.SAML,
                "acme.com", "https://idp.acme.com", "https://idp.acme.com/sso",
                null, samlCertPem, "sp-beta", null, Role.ENGINEER, true
        );

        when(orgRepo.findBySlug("acme")).thenReturn(Optional.of(orgA));
        when(orgRepo.findBySlug("beta")).thenReturn(Optional.of(orgB));
        when(cfgRepo.findByOrganizationId(orgAId)).thenReturn(Optional.of(oidcCfg));
        when(cfgRepo.findByOrganizationId(orgBId)).thenReturn(Optional.of(samlCfg));
        when(userRepo.findByEmailIgnoreCase(any())).thenReturn(Optional.empty());
        when(userRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(memberRepo.findByOrganizationIdAndUserId(any(), any())).thenReturn(Optional.empty());
        when(memberRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(encoder.encode(any())).thenReturn("encoded");

        SsoService ssoService = new SsoService(
                cfgRepo, orgRepo, userRepo, memberRepo, crypto, stateStore,
                new OidcSsoValidator(RestClient.builder(), om, new OutboundUrlValidator("127.0.0.1")), new SamlSsoValidator(),
                encoder, jwtService, auditLogService, om,
                "http://localhost:8080", "http://localhost:5173"
        );

        // 1. Forged OIDC state -> 401
        assertThatThrownBy(() -> ssoService.handleOidcCallback("acme", "code-1", "forged-state-xyz"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));

        // 2. Cross-org state (state created for acme submitted to beta) -> 401
        String loginUrl = ssoService.initiateOidcLogin("acme");
        String validState = UriComponentsBuilder.fromUriString(loginUrl).build().getQueryParams().getFirst("state");
        assertThatThrownBy(() -> ssoService.handleOidcCallback("beta", "code-1", validState))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));

        // 3. Reusing that state back on acme also fails (already consumed on cross-org probe)
        assertThatThrownBy(() -> ssoService.handleOidcCallback("acme", "code-1", validState))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));

        // 4. Nonce mismatch -> 401
        String loginUrl2 = ssoService.initiateOidcLogin("acme");
        var params2 = UriComponentsBuilder.fromUriString(loginUrl2).build().getQueryParams();
        nextIdToken = signOidcJwt("alice@acme.com", "wrong-nonce", Instant.now().plusSeconds(300));
        assertThatThrownBy(() -> ssoService.handleOidcCallback("acme", "code-2", params2.getFirst("state")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("INVALID_ID_TOKEN"));

        // 5. alg=none unsigned JWT -> 401
        String loginUrl3 = ssoService.initiateOidcLogin("acme");
        var params3 = UriComponentsBuilder.fromUriString(loginUrl3).build().getQueryParams();
        nextIdToken = new PlainJWT(new PlainHeader(), new JWTClaimsSet.Builder()
                .issuer(oidcBaseUrl).subject("s").audience("client-acme")
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("email", "alice@acme.com").claim("nonce", params3.getFirst("nonce"))
                .build()).serialize();
        assertThatThrownBy(() -> ssoService.handleOidcCallback("acme", "code-3", params3.getFirst("state")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("INVALID_ID_TOKEN"));

        // 6. HS256 algorithm confusion -> 401
        String loginUrl4 = ssoService.initiateOidcLogin("acme");
        var params4 = UriComponentsBuilder.fromUriString(loginUrl4).build().getQueryParams();
        SignedJWT hsJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .issuer(oidcBaseUrl).subject("s").audience("client-acme")
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("email", "alice@acme.com").claim("nonce", params4.getFirst("nonce"))
                .build());
        hsJwt.sign(new MACSigner(new byte[32]));
        nextIdToken = hsJwt.serialize();
        assertThatThrownBy(() -> ssoService.handleOidcCallback("acme", "code-4", params4.getFirst("state")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("INVALID_ID_TOKEN"));

        // 7. Subdomain / lookalike email spoofing across OIDC & SAML -> 403 SSO_DOMAIN_MISMATCH
        for (String spoofedEmail : List.of("user@evil-acme.com", "user@sub.acme.com", "victim@acme.com@evil.com")) {
            String lUrl = ssoService.initiateOidcLogin("acme");
            var qp = UriComponentsBuilder.fromUriString(lUrl).build().getQueryParams();
            nextIdToken = signOidcJwt(spoofedEmail, qp.getFirst("nonce"), Instant.now().plusSeconds(300));
            assertThatThrownBy(() -> ssoService.handleOidcCallback("acme", "code-spoof", qp.getFirst("state")))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

            String samlSpoof = buildSignedSamlResponse("https://idp.acme.com", "sp-beta", spoofedEmail);
            assertThatThrownBy(() -> ssoService.handleSamlAcs("beta", samlSpoof, null))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        }
    }

    private static String signOidcJwt(String email, String nonce, Instant exp) throws Exception {
        JWTClaimsSet.Builder b = new JWTClaimsSet.Builder()
                .issuer(oidcBaseUrl)
                .subject("oidc-sub")
                .audience("client-acme")
                .issueTime(new Date())
                .claim("email", email)
                .claim("nonce", nonce);
        if (exp != null) {
            b.expirationTime(Date.from(exp));
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("kid-1").build(), b.build());
        jwt.sign(new RSASSASigner(rsaJwk));
        return jwt.serialize();
    }

    private static String buildSignedSamlResponse(String issuer, String audience, String email) throws Exception {
        String respId = "_r_" + UUID.randomUUID().toString().replace("-", "");
        String assertId = "_a_" + UUID.randomUUID().toString().replace("-", "");
        String now = Instant.now().toString();
        String xml = """
                <samlp:Response xmlns:samlp="urn:oasis:names:tc:SAML:2.0:protocol"
                    xmlns:saml="urn:oasis:names:tc:SAML:2.0:assertion"
                    ID="%s" Version="2.0" IssueInstant="%s">
                  <saml:Issuer>%s</saml:Issuer>
                  <samlp:Status><samlp:StatusCode Value="urn:oasis:names:tc:SAML:2.0:status:Success"/></samlp:Status>
                  <saml:Assertion ID="%s" Version="2.0" IssueInstant="%s">
                    <saml:Issuer>%s</saml:Issuer>
                    <saml:Subject><saml:NameID>%s</saml:NameID></saml:Subject>
                    <saml:Conditions NotBefore="%s" NotOnOrAfter="%s">
                      <saml:AudienceRestriction><saml:Audience>%s</saml:Audience></saml:AudienceRestriction>
                    </saml:Conditions>
                  </saml:Assertion>
                </samlp:Response>
                """.formatted(
                respId, now, issuer,
                assertId, now, issuer, email,
                Instant.now().minusSeconds(30).toString(),
                Instant.now().plusSeconds(300).toString(),
                audience
        );
        Document doc = parseDom(xml.getBytes(StandardCharsets.UTF_8));
        Element assertionEl = (Element) doc.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Assertion").item(0);
        assertionEl.setIdAttribute("ID", true);

        XMLSignatureFactory fac = XMLSignatureFactory.getInstance("DOM");
        Reference ref = fac.newReference("#" + assertId, fac.newDigestMethod(DigestMethod.SHA256, null),
                List.of(fac.newTransform(Transform.ENVELOPED, (TransformParameterSpec) null),
                        fac.newTransform(CanonicalizationMethod.EXCLUSIVE, (TransformParameterSpec) null)),
                null, null);
        SignedInfo si = fac.newSignedInfo(
                fac.newCanonicalizationMethod(CanonicalizationMethod.EXCLUSIVE, (C14NMethodParameterSpec) null),
                fac.newSignatureMethod(SignatureMethod.RSA_SHA256, null),
                List.of(ref));
        KeyInfoFactory kif = fac.getKeyInfoFactory();
        X509Data x509Data = kif.newX509Data(List.of(samlCert));
        KeyInfo ki = kif.newKeyInfo(List.of(x509Data));
        fac.newXMLSignature(si, ki).sign(new DOMSignContext(samlKeyPair.getPrivate(), assertionEl));
        return toBase64(doc);
    }

    private static Document parseDom(byte[] xmlBytes) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        return dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xmlBytes));
    }

    private static String toBase64(Document doc) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(doc), new StreamResult(baos));
        return Base64.getEncoder().encodeToString(baos.toByteArray());
    }

    private static X509Certificate generateSelfSignedCert(KeyPair kp) throws Exception {
        byte[] serial = derWrap(0x02, BigInteger.valueOf(System.currentTimeMillis()).toByteArray());
        byte[] sigAlg = derWrap(0x30, concat(derOid("1.2.840.113549.1.1.11"), new byte[]{0x05, 0x00}));
        byte[] name = derWrap(0x30, derWrap(0x31, derWrap(0x30, concat(derOid("2.5.4.3"), derWrap(0x0C, "FlowTraceIdP".getBytes(StandardCharsets.UTF_8))))));
        byte[] validity = derWrap(0x30, concat(derWrap(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)), derWrap(0x17, "350101000000Z".getBytes(StandardCharsets.US_ASCII))));
        byte[] tbs = derWrap(0x30, concat(derWrap(0xA0, derWrap(0x02, BigInteger.valueOf(2).toByteArray())), serial, sigAlg, name, validity, name, kp.getPublic().getEncoded()));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sb = sig.sign();
        byte[] bs = new byte[sb.length + 1];
        System.arraycopy(sb, 0, bs, 1, sb.length);
        byte[] certDer = derWrap(0x30, concat(tbs, sigAlg, derWrap(0x03, bs)));
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(certDer));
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
            for (int j = enc.size() - 1; j >= 0; j--) out.write(enc.get(j) | (j > 0 ? 0x80 : 0));
        }
        return derWrap(0x06, out.toByteArray());
    }

    private static byte[] derWrap(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) out.write(len);
        else {
            byte[] lb = BigInteger.valueOf(len).toByteArray();
            int start = (lb[0] == 0) ? 1 : 0;
            out.write(0x80 | (lb.length - start));
            out.write(lb, start, lb.length - start);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... arrays) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] a : arrays) out.writeBytes(a);
        return out.toByteArray();
    }
}

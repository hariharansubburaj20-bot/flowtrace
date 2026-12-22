package io.flowtrace.api.sso;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.security.OutboundUrlValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

@Component
public class OidcSsoValidator {

    private static final Set<JWSAlgorithm> SUPPORTED_ALGS = Set.of(
            JWSAlgorithm.RS256, JWSAlgorithm.RS384, JWSAlgorithm.RS512,
            JWSAlgorithm.ES256, JWSAlgorithm.ES384, JWSAlgorithm.ES512
    );

    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;
    private final OutboundUrlValidator outboundUrlValidator;

    @Autowired
    public OidcSsoValidator(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            OutboundUrlValidator outboundUrlValidator) {
        this.restClientBuilder = restClientBuilder;
        this.objectMapper = objectMapper;
        this.outboundUrlValidator = outboundUrlValidator;
    }

    public OidcSsoValidator(RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
        this(restClientBuilder, objectMapper, new OutboundUrlValidator(""));
    }

    public OidcUserIdentity exchangeAndValidate(
            SsoConfig config,
            String code,
            String redirectUri,
            String clientSecret,
            String expectedNonce) {

        if (config.getTokenOrAcsUrl() == null || config.getTokenOrAcsUrl().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OIDC_TOKEN_URL_MISSING", "OIDC token endpoint URL is not configured");
        }
        if (config.getJwksOrCertPem() == null || config.getJwksOrCertPem().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OIDC_JWKS_MISSING", "OIDC JWKS URI or public key is not configured");
        }

        String idToken = exchangeCodeForIdToken(config, code, redirectUri, clientSecret);
        NimbusJwtDecoder decoder = buildDecoder(config.getJwksOrCertPem().trim());
        decoder.setJwtValidator(buildClaimsValidator(config, expectedNonce));

        Jwt jwt;
        try {
            jwt = decoder.decode(idToken);
        } catch (JwtException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_ID_TOKEN", "OIDC ID token validation failed: " + ex.getMessage());
        }

        String email = jwt.getClaimAsString("email");
        if (email == null || email.isBlank() || !email.contains("@")) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "OIDC_EMAIL_MISSING", "OIDC ID token missing valid email claim");
        }

        String fullName = jwt.getClaimAsString("name");
        if (fullName == null || fullName.isBlank()) {
            String given = jwt.getClaimAsString("given_name");
            String family = jwt.getClaimAsString("family_name");
            if (given != null && !given.isBlank()) {
                fullName = family != null && !family.isBlank() ? given + " " + family : given;
            } else {
                fullName = email.substring(0, email.indexOf('@'));
            }
        }

        return new OidcUserIdentity(email.trim(), fullName.trim());
    }

    private String exchangeCodeForIdToken(SsoConfig config, String code, String redirectUri, String clientSecret) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("redirect_uri", redirectUri);
        if (config.getClientId() != null) {
            form.add("client_id", config.getClientId());
        }
        if (clientSecret != null && !clientSecret.isBlank()) {
            form.add("client_secret", clientSecret);
        }

        String tokenUrl = config.getTokenOrAcsUrl().trim();
        outboundUrlValidator.validate(tokenUrl, "INVALID_OIDC_TOKEN_URL");

        try {
            RestClient client = restClientBuilder
                    .requestFactory(OutboundUrlValidator.createNonRedirectingRequestFactory(3_000, 5_000))
                    .build();
            String tokenResponse = client.post()
                    .uri(tokenUrl)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(String.class);

            if (tokenResponse == null || tokenResponse.isBlank()) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "OIDC_TOKEN_ERROR", "Empty token response from OIDC provider");
            }
            JsonNode json = objectMapper.readTree(tokenResponse);
            JsonNode idTokenNode = json.get("id_token");
            if (idTokenNode == null || idTokenNode.asText().isBlank()) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "OIDC_ID_TOKEN_MISSING", "OIDC token response did not include id_token");
            }
            return idTokenNode.asText();
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "OIDC_TOKEN_ERROR", "Failed to exchange OIDC authorization code: " + ex.getMessage());
        }
    }

    private NimbusJwtDecoder buildDecoder(String jwksOrPem) {
        try {
            if (jwksOrPem.startsWith("http://") || jwksOrPem.startsWith("https://")) {
                outboundUrlValidator.validate(jwksOrPem, "INVALID_OIDC_JWKS_URL");
                String jwksJson = restClientBuilder
                        .requestFactory(OutboundUrlValidator.createNonRedirectingRequestFactory(3_000, 5_000))
                        .build()
                        .get()
                        .uri(jwksOrPem)
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(String.class);
                if (jwksJson == null || jwksJson.isBlank()) {
                    throw new ApiException(HttpStatus.BAD_GATEWAY, "OIDC_JWKS_ERROR", "Empty JWKS response from " + jwksOrPem);
                }
                return decoderFromJwkSet(JWKSet.parse(jwksJson));
            }
            if (jwksOrPem.startsWith("{")) {
                try {
                    return decoderFromJwkSet(JWKSet.parse(jwksOrPem));
                } catch (Exception ignored) {
                    JWK single = JWK.parse(jwksOrPem);
                    return decoderFromJwkSet(new JWKSet(single));
                }
            }
            if (jwksOrPem.contains("BEGIN CERTIFICATE")) {
                String clean = jwksOrPem
                        .replace("-----BEGIN CERTIFICATE-----", "")
                        .replace("-----END CERTIFICATE-----", "")
                        .replaceAll("\\s+", "");
                byte[] der = Base64.getDecoder().decode(clean);
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                X509Certificate cert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
                return NimbusJwtDecoder.withPublicKey((RSAPublicKey) cert.getPublicKey()).build();
            }
            if (jwksOrPem.contains("BEGIN PUBLIC KEY")) {
                String clean = jwksOrPem
                        .replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "")
                        .replaceAll("\\s+", "");
                byte[] der = Base64.getDecoder().decode(clean);
                RSAPublicKey key = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
                return NimbusJwtDecoder.withPublicKey(key).build();
            }
            throw new ApiException(HttpStatus.BAD_REQUEST, "OIDC_JWKS_INVALID", "Unsupported JWKS/PEM format");
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "OIDC_JWKS_ERROR", "Failed to load OIDC verification key: " + ex.getMessage());
        }
    }

    private static NimbusJwtDecoder decoderFromJwkSet(JWKSet jwkSet) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(SUPPORTED_ALGS, new ImmutableJWKSet<>(jwkSet)));
        return new NimbusJwtDecoder(processor);
    }

    private static OAuth2TokenValidator<Jwt> buildClaimsValidator(SsoConfig config, String expectedNonce) {
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        validators.add(JwtValidators.createDefaultWithIssuer(config.getIssuerUrl().trim()));
        validators.add(jwt -> {
            if (jwt.getExpiresAt() == null) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("missing_exp", "ID token missing exp claim", null));
            }
            return OAuth2TokenValidatorResult.success();
        });

        if (config.getClientId() != null && !config.getClientId().isBlank()) {
            String expectedAud = config.getClientId().trim();
            validators.add(jwt -> {
                List<String> aud = jwt.getAudience();
                if (aud != null && aud.contains(expectedAud)) {
                    return OAuth2TokenValidatorResult.success();
                }
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_audience", "ID token audience mismatch", null));
            });
        }

        if (expectedNonce != null && !expectedNonce.isBlank()) {
            validators.add(jwt -> {
                String tokenNonce = jwt.getClaimAsString("nonce");
                if (expectedNonce.equals(tokenNonce)) {
                    return OAuth2TokenValidatorResult.success();
                }
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_nonce", "ID token nonce mismatch", null));
            });
        }

        return new DelegatingOAuth2TokenValidator<>(validators);
    }

    public record OidcUserIdentity(String email, String fullName) {
    }
}

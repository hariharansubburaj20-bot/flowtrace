package io.flowtrace.api.sso;

import io.flowtrace.api.service.AuthService.AuthResult;
import io.flowtrace.api.sso.SsoDtos.SsoConfigRequest;
import io.flowtrace.api.sso.SsoDtos.SsoConfigResponse;
import io.flowtrace.api.sso.SsoDtos.SsoDiscoveryResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
public class SsoController {

    private final SsoService ssoService;

    public SsoController(SsoService ssoService) {
        this.ssoService = ssoService;
    }

    @GetMapping("/v1/orgs/{orgId}/sso")
    public ResponseEntity<SsoConfigResponse> getSsoConfig(@PathVariable UUID orgId) {
        return ResponseEntity.ok(ssoService.getConfig(orgId));
    }

    @PutMapping("/v1/orgs/{orgId}/sso")
    public ResponseEntity<SsoConfigResponse> upsertSsoConfig(
            @PathVariable UUID orgId,
            @Valid @RequestBody SsoConfigRequest request) {
        return ResponseEntity.ok(ssoService.upsertConfig(orgId, request));
    }

    @GetMapping("/v1/auth/sso/discover")
    public ResponseEntity<SsoDiscoveryResponse> discover(@RequestParam String email) {
        return ResponseEntity.ok(ssoService.discover(email));
    }

    @GetMapping("/v1/auth/sso/oidc/{orgSlug}/login")
    public ResponseEntity<Void> oidcLogin(@PathVariable String orgSlug) {
        String redirectUrl = ssoService.initiateOidcLogin(orgSlug);
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(redirectUrl))
                .build();
    }

    @RequestMapping(value = "/v1/auth/sso/oidc/{orgSlug}/callback", method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<?> oidcCallback(
            @PathVariable String orgSlug,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String format,
            @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String acceptHeader) {
        AuthResult authResult = ssoService.handleOidcCallback(orgSlug, code, state);
        return respondWithJwtOrRedirect(authResult, format, acceptHeader);
    }

    @GetMapping("/v1/auth/sso/saml/{orgSlug}/login")
    public ResponseEntity<Void> samlLogin(@PathVariable String orgSlug) {
        String redirectUrl = ssoService.initiateSamlLogin(orgSlug);
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(redirectUrl))
                .build();
    }

    @PostMapping(value = "/v1/auth/sso/saml/{orgSlug}/acs", consumes = {MediaType.APPLICATION_FORM_URLENCODED_VALUE, MediaType.ALL_VALUE})
    public ResponseEntity<?> samlAcs(
            @PathVariable String orgSlug,
            @RequestParam(name = "SAMLResponse", required = false) String samlResponse,
            @RequestParam(name = "RelayState", required = false) String relayState,
            @RequestParam(required = false) String format,
            @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String acceptHeader) {
        AuthResult authResult = ssoService.handleSamlAcs(orgSlug, samlResponse, relayState);
        return respondWithJwtOrRedirect(authResult, format, acceptHeader);
    }

    private ResponseEntity<?> respondWithJwtOrRedirect(AuthResult authResult, String format, String acceptHeader) {
        boolean wantsJson = "json".equalsIgnoreCase(format)
                || (acceptHeader != null && acceptHeader.contains(MediaType.APPLICATION_JSON_VALUE) && !acceptHeader.contains(MediaType.TEXT_HTML_VALUE));
        boolean wantsHtmlRedirect = !wantsJson && acceptHeader != null && acceptHeader.contains(MediaType.TEXT_HTML_VALUE);

        if (wantsHtmlRedirect) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(ssoService.buildFrontendRedirectUrl(authResult)))
                    .build();
        }
        return ResponseEntity.ok(authResult);
    }
}

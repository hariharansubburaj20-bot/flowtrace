package io.flowtrace.api.security;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuthRateLimitFilterTest {

    @Test
    void enforcesSlidingWindowInMemoryFallbackWith429AndRetryAfter() throws Exception {
        AuthRateLimitFilter filter = new AuthRateLimitFilter((StringRedisTemplate) null, true, 2, 60, 100, false);

        for (int i = 0; i < 2; i++) {
            MockHttpServletResponse res = invoke(filter, "POST", "/v1/auth/login", "10.1.1.1", null);
            assertThat(res.getStatus()).isEqualTo(200);
        }

        // 3rd request from same IP on login is rejected with 429 + Retry-After
        MockHttpServletResponse blocked = invoke(filter, "POST", "/v1/auth/login", "10.1.1.1", null);
        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(blocked.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("60");
        assertThat(blocked.getContentAsString()).contains("RATE_LIMITED");

        // Spoofed X-Forwarded-For does not bypass when trustForwardedFor=false
        MockHttpServletResponse spoofed = invoke(filter, "POST", "/v1/auth/login", "10.1.1.1", "203.0.113.9");
        assertThat(spoofed.getStatus()).isEqualTo(429);

        // Separate bucket (register) and different IP are unaffected
        assertThat(invoke(filter, "POST", "/v1/auth/register", "10.1.1.1", null).getStatus()).isEqualTo(200);
        assertThat(invoke(filter, "POST", "/v1/auth/login", "10.1.1.2", null).getStatus()).isEqualTo(200);

        // Non-auth endpoints are never rate-limited
        for (int i = 0; i < 5; i++) {
            assertThat(invoke(filter, "GET", "/v1/projects", "10.1.1.1", null).getStatus()).isEqualTo(200);
        }
    }

    @Test
    void protectsSsoCallbacksAndUsesRedisScriptWithFallbackOnRedisFailure() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(1L, 0L);

        AuthRateLimitFilter filter = new AuthRateLimitFilter(redis, true, 1, 30, 100, false);

        assertThat(invoke(filter, "GET", "/v1/auth/sso/oidc/acme/callback", "10.2.2.2", null).getStatus()).isEqualTo(200);
        MockHttpServletResponse limited = invoke(filter, "POST", "/v1/sso/token", "10.2.2.2", null);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("30");

        // Redis outage falls back cleanly to bounded in-memory limiter (limit=1)
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("Redis down"));
        assertThat(invoke(filter, "POST", "/v1/auth/register", "10.3.3.3", null).getStatus()).isEqualTo(200);
        assertThat(invoke(filter, "POST", "/v1/auth/register", "10.3.3.3", null).getStatus()).isEqualTo(429);
    }

    @Test
    void resolvesExpectedBuckets() {
        assertThat(AuthRateLimitFilter.resolveBucket("/v1/auth/login")).isEqualTo("login");
        assertThat(AuthRateLimitFilter.resolveBucket("/v1/auth/register")).isEqualTo("register");
        assertThat(AuthRateLimitFilter.resolveBucket("/v1/auth/sso/oidc/acme/callback")).isEqualTo("sso");
        assertThat(AuthRateLimitFilter.resolveBucket("/v1/auth/sso/saml/acme/acs")).isEqualTo("sso");
        assertThat(AuthRateLimitFilter.resolveBucket("/v1/sso/callback")).isEqualTo("sso");
        assertThat(AuthRateLimitFilter.resolveBucket("/v1/auth/me")).isNull();
        assertThat(AuthRateLimitFilter.resolveBucket("/actuator/health")).isNull();
    }

    private static MockHttpServletResponse invoke(
            AuthRateLimitFilter filter,
            String method,
            String uri,
            String remoteAddr,
            String xff) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        req.setRemoteAddr(remoteAddr);
        if (xff != null) {
            req.addHeader("X-Forwarded-For", xff);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);
        return res;
    }
}

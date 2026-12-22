package io.flowtrace.ingestion.service;

import io.flowtrace.ingestion.service.ApiKeyAuthService.TenantKeyContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ApiKeyAuthServiceTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private JdbcTemplate jdbcTemplate;
    private ApiKeyAuthService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new ApiKeyAuthService(redisTemplate, jdbcTemplate);
    }

    @Test
    void shouldReturnEmptyForBlankOrNullKey() {
        assertThat(service.resolve(null)).isEmpty();
        assertThat(service.resolve("   ")).isEmpty();
        verifyNoInteractions(redisTemplate, jdbcTemplate);
    }

    @Test
    void shouldReturnCachedTenantOrEmptyOnInvalidSentinel() {
        UUID orgId = UUID.randomUUID();
        UUID projId = UUID.randomUUID();
        String key = "ft_live_cached";
        String hash = sha256Hex(key);

        when(valueOperations.get("ft:apikey:" + hash)).thenReturn(orgId + ":" + projId);
        Optional<TenantKeyContext> resolved = service.resolve(key);
        assertThat(resolved).contains(new TenantKeyContext(orgId, projId));
        verifyNoInteractions(jdbcTemplate);

        String invalidKey = "ft_live_revoked";
        String invalidHash = sha256Hex(invalidKey);
        when(valueOperations.get("ft:apikey:" + invalidHash)).thenReturn("INVALID");
        assertThat(service.resolve(invalidKey)).isEmpty();
        verify(jdbcTemplate, never()).query(any(), any(RowMapper.class), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldQuerySecurityDefinerFunctionOnCacheMissAndCacheResult() {
        UUID orgId = UUID.randomUUID();
        UUID projId = UUID.randomUUID();
        String key = "ft_live_miss";
        String hash = sha256Hex(key);

        when(valueOperations.get("ft:apikey:" + hash)).thenReturn(null);
        when(jdbcTemplate.query(eq(ApiKeyAuthService.LOOKUP_API_KEY_SQL), any(RowMapper.class), eq(hash)))
                .thenReturn(List.of(new TenantKeyContext(orgId, projId)));

        assertThat(service.resolve("  " + key + "  ")).contains(new TenantKeyContext(orgId, projId));
        verify(jdbcTemplate).query(eq(ApiKeyAuthService.LOOKUP_API_KEY_SQL), any(RowMapper.class), eq(hash));
        verify(valueOperations).set("ft:apikey:" + hash, orgId + ":" + projId, Duration.ofMinutes(5));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldCacheInvalidSentinelOnEmptySecurityDefinerLookup() {
        String key = "ft_live_unknown";
        String hash = sha256Hex(key);

        when(valueOperations.get("ft:apikey:" + hash)).thenReturn(null);
        when(jdbcTemplate.query(eq(ApiKeyAuthService.LOOKUP_API_KEY_SQL), any(RowMapper.class), eq(hash)))
                .thenReturn(List.of());

        assertThat(service.resolve(key)).isEmpty();
        verify(valueOperations).set("ft:apikey:" + hash, "INVALID", Duration.ofSeconds(30));
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}

package io.flowtrace.ingestion.service;

import io.flowtrace.ingestion.service.RateLimiterService.RateLimitDecision;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RateLimiterServiceTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOperations;
    private UUID projectId;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        projectId = UUID.randomUUID();
    }

    @Test
    void shouldAllowFirstIncrementAndSetWindowTtl() {
        when(valueOperations.increment(startsWith("ft:rl:" + projectId + ":"), eq(10L))).thenReturn(10L);
        RateLimiterService service = new RateLimiterService(redisTemplate, 100L, false);

        assertThat(service.check(projectId, 10)).isEqualTo(RateLimitDecision.ALLOWED);
        verify(redisTemplate).expire(startsWith("ft:rl:" + projectId + ":"), eq(Duration.ofSeconds(75)));
    }

    @Test
    void shouldAllowSubsequentIncrementWithoutResettingTtl() {
        when(valueOperations.increment(startsWith("ft:rl:" + projectId + ":"), eq(10L))).thenReturn(50L);
        RateLimiterService service = new RateLimiterService(redisTemplate, 100L, false);

        assertThat(service.check(projectId, 10)).isEqualTo(RateLimitDecision.ALLOWED);
        assertThat(service.allow(projectId, 10)).isTrue();
        verify(redisTemplate, never()).expire(anyString(), eq(Duration.ofSeconds(75)));
    }

    @Test
    void shouldReturnRateLimitedWhenQuotaExceeded() {
        when(valueOperations.increment(startsWith("ft:rl:" + projectId + ":"), eq(25L))).thenReturn(101L);
        RateLimiterService service = new RateLimiterService(redisTemplate, 100L, false);

        assertThat(service.check(projectId, 25)).isEqualTo(RateLimitDecision.RATE_LIMITED);
        assertThat(service.allow(projectId, 25)).isFalse();
    }

    @Test
    void shouldFailClosedWhenRedisReturnsNullByDefault() {
        when(valueOperations.increment(anyString(), anyLong())).thenReturn(null);
        RateLimiterService service = new RateLimiterService(redisTemplate, 100L);

        assertThat(service.check(projectId, 5)).isEqualTo(RateLimitDecision.UNAVAILABLE);
        assertThat(service.allow(projectId, 5)).isFalse();
    }

    @Test
    void shouldFailOpenWhenRedisReturnsNullAndFailOpenEnabled() {
        when(valueOperations.increment(anyString(), anyLong())).thenReturn(null);
        RateLimiterService service = new RateLimiterService(redisTemplate, 100L, true);

        assertThat(service.check(projectId, 5)).isEqualTo(RateLimitDecision.ALLOWED);
        assertThat(service.allow(projectId, 5)).isTrue();
    }

    @Test
    void shouldFailClosedOnRedisExceptionWhenFailOpenDisabled() {
        when(valueOperations.increment(anyString(), anyLong()))
                .thenThrow(new RedisConnectionFailureException("Redis down"));
        RateLimiterService service = new RateLimiterService(redisTemplate, 100L, false);

        assertThat(service.check(projectId, 5)).isEqualTo(RateLimitDecision.UNAVAILABLE);
        assertThat(service.allow(projectId, 5)).isFalse();
    }

    @Test
    void shouldFailOpenOnRedisExceptionWhenFailOpenEnabled() {
        when(valueOperations.increment(anyString(), anyLong()))
                .thenThrow(new RedisConnectionFailureException("Redis down"));
        RateLimiterService service = new RateLimiterService(redisTemplate, 100L, true);

        assertThat(service.check(projectId, 5)).isEqualTo(RateLimitDecision.ALLOWED);
        assertThat(service.allow(projectId, 5)).isTrue();
    }

    @Test
    void shouldAllowNonPositiveEventCountWithoutCallingRedis() {
        RateLimiterService service = new RateLimiterService(redisTemplate, 100L, false);

        assertThat(service.check(projectId, 0)).isEqualTo(RateLimitDecision.ALLOWED);
        verify(redisTemplate, never()).opsForValue();
    }
}

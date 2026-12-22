package io.flowtrace.ingestion.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    private final StringRedisTemplate redisTemplate;
    private final long maxEventsPerMinute;
    private final boolean failOpen;

    public RateLimiterService(StringRedisTemplate redisTemplate, long maxEventsPerMinute) {
        this(redisTemplate, maxEventsPerMinute, false);
    }

    @Autowired
    public RateLimiterService(
            StringRedisTemplate redisTemplate,
            @Value("${flowtrace.ingestion.max-events-per-minute-per-project:100000}") long maxEventsPerMinute,
            @Value("${flowtrace.ingestion.rate-limit.fail-open:false}") boolean failOpen) {
        this.redisTemplate = redisTemplate;
        this.maxEventsPerMinute = maxEventsPerMinute;
        this.failOpen = failOpen;
    }

    public boolean allow(UUID projectId, int eventCount) {
        return check(projectId, eventCount) == RateLimitDecision.ALLOWED;
    }

    public RateLimitDecision check(UUID projectId, int eventCount) {
        if (eventCount <= 0) {
            return RateLimitDecision.ALLOWED;
        }
        long currentMinute = Instant.now().getEpochSecond() / 60;
        String key = "ft:rl:" + projectId + ":" + currentMinute;
        try {
            Long total = redisTemplate.opsForValue().increment(key, eventCount);
            if (total == null) {
                log.warn("Redis rate limiter returned null for project {}; failOpen={}", projectId, failOpen);
                return failOpen ? RateLimitDecision.ALLOWED : RateLimitDecision.UNAVAILABLE;
            }
            if (total == eventCount) {
                redisTemplate.expire(key, Duration.ofSeconds(75));
            }
            return total <= maxEventsPerMinute ? RateLimitDecision.ALLOWED : RateLimitDecision.RATE_LIMITED;
        } catch (RuntimeException ex) {
            log.warn("Redis rate limiter error for project {} (failOpen={}): {}",
                    projectId, failOpen, ex.getClass().getSimpleName());
            return failOpen ? RateLimitDecision.ALLOWED : RateLimitDecision.UNAVAILABLE;
        }
    }

    public enum RateLimitDecision {
        ALLOWED,
        RATE_LIMITED,
        UNAVAILABLE
    }
}

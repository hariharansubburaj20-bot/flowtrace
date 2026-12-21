package io.flowtrace.ingestion.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class RateLimiterService {

    private final StringRedisTemplate redisTemplate;
    private final long maxEventsPerMinute;

    public RateLimiterService(
            StringRedisTemplate redisTemplate,
            @Value("${flowtrace.ingestion.max-events-per-minute-per-project:100000}") long maxEventsPerMinute) {
        this.redisTemplate = redisTemplate;
        this.maxEventsPerMinute = maxEventsPerMinute;
    }

    public boolean allow(UUID projectId, int eventCount) {
        long currentMinute = Instant.now().getEpochSecond() / 60;
        String key = "ft:rl:" + projectId + ":" + currentMinute;
        Long total = redisTemplate.opsForValue().increment(key, eventCount);
        if (total != null && total == eventCount) {
            redisTemplate.expire(key, Duration.ofSeconds(75));
        }
        return total == null || total <= maxEventsPerMinute;
    }
}

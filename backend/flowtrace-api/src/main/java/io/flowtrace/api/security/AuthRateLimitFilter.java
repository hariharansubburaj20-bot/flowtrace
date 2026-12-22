package io.flowtrace.api.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sliding-window per-IP rate limiter for unauthenticated auth &amp; SSO endpoints.
 * Uses an atomic Redis sorted-set Lua script when Redis is available, with a bounded
 * in-memory fallback when Redis is absent or temporarily unreachable.
 */
@Component
public class AuthRateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AuthRateLimitFilter.class);
    private static final String KEY_PREFIX = "ft:auth:rl:";

    // Atomic sliding window via Redis sorted set.
    // KEYS[1] = bucket key, ARGV[1] = nowMs, ARGV[2] = windowMs, ARGV[3] = limit, ARGV[4] = uniqueMember
    // Returns 1 if allowed, or 0 if rate-limited.
    private static final DefaultRedisScript<Long> SLIDING_WINDOW_SCRIPT = buildScript();

    private final StringRedisTemplate redisTemplate;
    private final boolean enabled;
    private final int maxRequests;
    private final long windowSeconds;
    private final long windowMs;
    private final int maxLocalEntries;
    private final boolean trustForwardedFor;
    private final ConcurrentHashMap<String, Deque<Long>> localWindows = new ConcurrentHashMap<>();
    private volatile long redisBackoffUntilMs = 0L;

    @Autowired
    public AuthRateLimitFilter(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            @Value("${flowtrace.security.auth-rate-limit.enabled:true}") boolean enabled,
            @Value("${flowtrace.security.auth-rate-limit.max-requests:30}") int maxRequests,
            @Value("${flowtrace.security.auth-rate-limit.window-seconds:60}") long windowSeconds,
            @Value("${flowtrace.security.auth-rate-limit.max-local-entries:10000}") int maxLocalEntries,
            @Value("${flowtrace.security.auth-rate-limit.trust-forwarded-for:false}") boolean trustForwardedFor) {
        this(redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null,
                enabled, maxRequests, windowSeconds, maxLocalEntries, trustForwardedFor);
    }

    public AuthRateLimitFilter(
            StringRedisTemplate redisTemplate,
            boolean enabled,
            int maxRequests,
            long windowSeconds,
            int maxLocalEntries,
            boolean trustForwardedFor) {
        this.redisTemplate = redisTemplate;
        this.enabled = enabled;
        this.maxRequests = Math.max(1, maxRequests);
        this.windowSeconds = Math.max(1L, windowSeconds);
        this.windowMs = this.windowSeconds * 1000L;
        this.maxLocalEntries = Math.max(16, maxLocalEntries);
        this.trustForwardedFor = trustForwardedFor;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        if (!enabled) {
            filterChain.doFilter(request, response);
            return;
        }

        String bucket = resolveBucket(request.getRequestURI());
        if (bucket == null) {
            filterChain.doFilter(request, response);
            return;
        }

        String clientIp = resolveClientIp(request);
        String key = KEY_PREFIX + bucket + ":" + clientIp;
        long nowMs = Instant.now().toEpochMilli();

        if (!allowRequest(key, nowMs)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(windowSeconds));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(
                    "{\"error\":\"RATE_LIMITED\",\"message\":\"Too many authentication attempts. Please retry later.\"}"
            );
            return;
        }

        filterChain.doFilter(request, response);
    }

    static String resolveBucket(String uri) {
        if (uri == null) {
            return null;
        }
        if ("/v1/auth/login".equals(uri)) {
            return "login";
        }
        if ("/v1/auth/register".equals(uri)) {
            return "register";
        }
        if (uri.startsWith("/v1/auth/sso/") || uri.startsWith("/v1/sso/")) {
            return "sso";
        }
        return null;
    }

    private String resolveClientIp(HttpServletRequest request) {
        if (trustForwardedFor) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                int comma = forwarded.indexOf(',');
                String first = (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
                if (!first.isEmpty()) {
                    return first.length() > 64 ? first.substring(0, 64) : first;
                }
            }
        }
        String remote = request.getRemoteAddr();
        return (remote != null && !remote.isBlank()) ? remote : "unknown";
    }

    private boolean allowRequest(String key, long nowMs) {
        if (redisTemplate != null && nowMs >= redisBackoffUntilMs) {
            try {
                String member = nowMs + ":" + UUID.randomUUID();
                Long result = redisTemplate.execute(
                        SLIDING_WINDOW_SCRIPT,
                        List.of(key),
                        String.valueOf(nowMs),
                        String.valueOf(windowMs),
                        String.valueOf(maxRequests),
                        member
                );
                if (result != null) {
                    return result == 1L;
                }
                log.warn("Redis auth rate-limit script returned null; using bounded in-memory fallback");
            } catch (Exception ex) {
                log.warn("Redis unavailable for auth rate limit; using bounded in-memory fallback: {}", ex.getMessage());
                redisBackoffUntilMs = nowMs + 15_000L;
            }
        }
        return allowLocal(key, nowMs);
    }

    private boolean allowLocal(String key, long nowMs) {
        long cutoff = nowMs - windowMs;
        if (!localWindows.containsKey(key) && localWindows.size() >= maxLocalEntries) {
            evictExpiredLocal(cutoff);
            if (localWindows.size() >= maxLocalEntries) {
                // Hard bound reached: fail closed rather than allowing unbounded memory growth
                return false;
            }
        }

        Deque<Long> timestamps = localWindows.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxRequests) {
                return false;
            }
            timestamps.addLast(nowMs);
            return true;
        }
    }

    private void evictExpiredLocal(long cutoff) {
        for (Map.Entry<String, Deque<Long>> entry : localWindows.entrySet()) {
            Deque<Long> deque = entry.getValue();
            synchronized (deque) {
                while (!deque.isEmpty() && deque.peekFirst() <= cutoff) {
                    deque.pollFirst();
                }
                if (deque.isEmpty()) {
                    localWindows.remove(entry.getKey(), deque);
                }
            }
        }
    }

    private static DefaultRedisScript<Long> buildScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setResultType(Long.class);
        script.setScriptText("""
                local key = KEYS[1]
                local now = tonumber(ARGV[1])
                local window = tonumber(ARGV[2])
                local limit = tonumber(ARGV[3])
                local member = ARGV[4]
                redis.call('ZREMRANGEBYSCORE', key, '-inf', now - window)
                local count = redis.call('ZCARD', key)
                if count >= limit then
                    redis.call('PEXPIRE', key, window)
                    return 0
                end
                redis.call('ZADD', key, now, member)
                redis.call('PEXPIRE', key, window)
                return 1
                """);
        return script;
    }
}

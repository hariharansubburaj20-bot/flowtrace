package io.flowtrace.api.sso;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SsoStateStore {

    private static final Logger log = LoggerFactory.getLogger(SsoStateStore.class);
    private static final String REDIS_PREFIX = "flowtrace:sso:state:";
    private static final Duration STATE_TTL = Duration.ofMinutes(5);
    private static final int MAX_LOCAL_STATES = 5000;

    private final SecureRandom secureRandom = new SecureRandom();
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, LocalEntry> localCache = new ConcurrentHashMap<>();
    private volatile Instant redisBackoffUntil = Instant.EPOCH;

    public SsoStateStore(ObjectProvider<StringRedisTemplate> redisTemplateProvider, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplateProvider.getIfAvailable();
        this.objectMapper = objectMapper;
    }

    public String createState(String orgSlug, SsoProviderType providerType, String nonce) {
        byte[] bytes = new byte[24];
        secureRandom.nextBytes(bytes);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        StoredState payload = new StoredState(orgSlug, providerType, nonce, Instant.now().plus(STATE_TTL));

        if (canUseRedis()) {
            try {
                String json = objectMapper.writeValueAsString(payload);
                redisTemplate.opsForValue().set(REDIS_PREFIX + state, json, STATE_TTL);
                return state;
            } catch (Exception ex) {
                log.debug("Redis unavailable for SSO state, using bounded local cache: {}", ex.getMessage());
                redisBackoffUntil = Instant.now().plusSeconds(30);
            }
        }

        evictExpiredIfNeeded();
        localCache.put(state, new LocalEntry(payload, payload.expiresAt()));
        return state;
    }

    public StoredState consumeState(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        String key = state.trim();

        if (canUseRedis()) {
            try {
                String json = redisTemplate.opsForValue().getAndDelete(REDIS_PREFIX + key);
                if (json != null) {
                    StoredState parsed = objectMapper.readValue(json, StoredState.class);
                    return parsed.expiresAt().isAfter(Instant.now()) ? parsed : null;
                }
            } catch (Exception ex) {
                log.debug("Redis unavailable when consuming SSO state: {}", ex.getMessage());
                redisBackoffUntil = Instant.now().plusSeconds(30);
            }
        }

        LocalEntry entry = localCache.remove(key);
        if (entry == null || entry.expiresAt().isBefore(Instant.now())) {
            return null;
        }
        return entry.state();
    }

    public String generateNonce() {
        byte[] bytes = new byte[24];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private boolean canUseRedis() {
        return redisTemplate != null && Instant.now().isAfter(redisBackoffUntil);
    }

    private void evictExpiredIfNeeded() {
        Instant now = Instant.now();
        if (localCache.size() >= MAX_LOCAL_STATES) {
            localCache.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
            if (localCache.size() >= MAX_LOCAL_STATES) {
                int toRemove = localCache.size() - MAX_LOCAL_STATES + 100;
                for (Map.Entry<String, LocalEntry> e : localCache.entrySet()) {
                    if (toRemove-- <= 0) break;
                    localCache.remove(e.getKey());
                }
            }
        }
    }

    public record StoredState(String orgSlug, SsoProviderType providerType, String nonce, Instant expiresAt) {
    }

    private record LocalEntry(StoredState state, Instant expiresAt) {
    }
}

package io.flowtrace.ingestion.service;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class ApiKeyAuthService {

    private static final Duration CACHE_TTL = Duration.ofMinutes(5);
    private static final String CACHE_PREFIX = "ft:apikey:";

    private final StringRedisTemplate redisTemplate;
    private final JdbcTemplate jdbcTemplate;

    public ApiKeyAuthService(StringRedisTemplate redisTemplate, JdbcTemplate jdbcTemplate) {
        this.redisTemplate = redisTemplate;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<TenantKeyContext> resolve(String plaintextKey) {
        if (plaintextKey == null || plaintextKey.isBlank()) {
            return Optional.empty();
        }
        String hash = sha256Hex(plaintextKey.trim());
        String cacheKey = CACHE_PREFIX + hash;

        String cached = redisTemplate.opsForValue().get(cacheKey);
        if (cached != null) {
            if ("INVALID".equals(cached)) {
                return Optional.empty();
            }
            String[] parts = cached.split(":");
            if (parts.length == 2) {
                return Optional.of(new TenantKeyContext(UUID.fromString(parts[0]), UUID.fromString(parts[1])));
            }
        }

        // Read-only fallback to PostgreSQL on cache miss (zero DB writes in ingestion path)
        List<TenantKeyContext> rows = jdbcTemplate.query(
                "SELECT organization_id, project_id FROM api_keys WHERE key_hash = ? AND revoked_at IS NULL",
                (rs, rowNum) -> new TenantKeyContext(
                        UUID.fromString(rs.getString("organization_id")),
                        UUID.fromString(rs.getString("project_id"))
                ),
                hash
        );

        if (rows.isEmpty()) {
            redisTemplate.opsForValue().set(cacheKey, "INVALID", Duration.ofSeconds(30));
            return Optional.empty();
        }

        TenantKeyContext ctx = rows.getFirst();
        redisTemplate.opsForValue().set(cacheKey, ctx.organizationId() + ":" + ctx.projectId(), CACHE_TTL);
        return Optional.of(ctx);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public record TenantKeyContext(UUID organizationId, UUID projectId) {
    }
}

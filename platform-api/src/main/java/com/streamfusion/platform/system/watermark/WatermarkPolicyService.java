package com.streamfusion.platform.system.watermark;

import static com.streamfusion.platform.common.exception.BusinessException.error;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.guard.IpAddresses;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@RequiredArgsConstructor
public class WatermarkPolicyService {
    private static final Logger LOG = LoggerFactory.getLogger(WatermarkPolicyService.class);
    static final String REDIS_KEY = "streamfusion:watermark:policy:v1";
    static final Duration REDIS_TTL = Duration.ofMinutes(5);
    // Compare decimal versions as strings: Redis Lua numbers lose precision above 2^53.
    static final DefaultRedisScript<String> STORE_POLICY =
            new DefaultRedisScript<>(
                    """
            local current = redis.call('GET', KEYS[1])
            local version = current and string.match(current, '^[01]|[01]|(%d+)$')
            local incoming = ARGV[2]
            if version and (#version > #incoming or (#version == #incoming and version >= incoming)) then
                return current
            end
            redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[3])
            return ARGV[1]
            """,
                    String.class);
    static final long FALLBACK_CACHE_TTL_MS = 5_000L;

    private final JdbcTemplate jdbc;
    private final CurrentUserService current;
    private final AccessService access;
    private final AccessWriteLock coordination;
    private final AuditService audit;
    private final ObjectProvider<StringRedisTemplate> redisProvider;

    private volatile CachedPolicy cached;

    public record Policy(boolean visible, boolean fullIp, String version) {}

    public record Command(Boolean visible, Boolean fullIp, String version) {}

    public record Display(String text, String version) {}

    private record CachedPolicy(Policy value, long expiresAtMs) {}

    Policy policy() {
        StringRedisTemplate redis = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (redis != null) {
            try {
                Policy shared = decode(redis.opsForValue().get(REDIS_KEY));
                if (shared != null) return remember(shared);
            } catch (RuntimeException ex) {
                LOG.warn(
                        "Watermark cache read failed traceId={} type={}",
                        MDC.get("traceId"),
                        ex.getClass().getSimpleName());
                redis = null;
            }
        }
        CachedPolicy local = cached;
        if (local != null && System.currentTimeMillis() < local.expiresAtMs()) return local.value();
        return publish(loadPolicyFromDb(), redis);
    }

    private synchronized Policy remember(Policy policy) {
        if (cached != null
                && Long.parseLong(cached.value().version()) > Long.parseLong(policy.version())) {
            return cached.value();
        }
        cached = new CachedPolicy(policy, System.currentTimeMillis() + FALLBACK_CACHE_TTL_MS);
        return policy;
    }

    private Policy loadPolicyFromDb() {
        return jdbc.queryForObject(
                "SELECT visible, full_ip, version FROM sys_watermark_policy WHERE id=1",
                (r, i) -> new Policy(r.getBoolean(1), r.getBoolean(2), r.getString(3)));
    }

    void invalidateCache() {
        cached = null;
        StringRedisTemplate redis = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (redis != null) {
            try {
                redis.delete(REDIS_KEY);
            } catch (RuntimeException ex) {
                LOG.warn(
                        "Watermark policy Redis delete failed traceId={} type={}",
                        MDC.get("traceId"),
                        ex.getClass().getSimpleName());
            }
        }
    }

    public Display display(String username, String ip) {
        return display(policy(), username, ip);
    }

    static Display display(Policy policy, String username, String ip) {
        if (!policy.visible()) return new Display("", policy.version());
        String address = formatAddress(ip, policy.fullIp());
        String label = username == null || username.isBlank() ? "user" : username.trim();
        return new Display(label + " · " + address, policy.version());
    }

    static String formatAddress(String ip, boolean fullIp) {
        if (ip == null || ip.isBlank()) return "未知IP";
        String normalized;
        try {
            normalized = IpAddresses.canonical(ip.trim());
        } catch (IllegalArgumentException ignored) {
            return "未知IP";
        }
        if (fullIp) return normalized;
        int dot = normalized.lastIndexOf('.');
        if (dot >= 0) return normalized.substring(0, dot + 1) + "xxx";
        String[] parts = normalized.split(":");
        int prefixCount = Math.min(4, parts.length);
        return String.join(":", Arrays.copyOf(parts, prefixCount)) + ":…";
    }

    long administrator() {
        long actor = current.requireNormal().getId();
        if (!access.hasModuleAccess(actor, "watermark")) throw error(ErrorCode.FORBIDDEN);
        return actor;
    }

    public Policy settings() {
        administrator();
        return loadPolicyFromDb();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Policy save(Command input, AuditContextDto context) {
        if (!coordination.acquire()) throw error(ErrorCode.FORBIDDEN);
        long actor = administrator();
        if (input == null || input.visible() == null || input.fullIp() == null)
            throw error(ErrorCode.VALIDATION_ERROR);
        long version = DecimalInput.version(input.version(), "version");
        if (version == Long.MAX_VALUE) throw error(ErrorCode.VERSION_EXHAUSTED);
        if (jdbc.update(
                        "UPDATE sys_watermark_policy SET visible=?, full_ip=?, version=version+1 WHERE id=1 AND version=?",
                        input.visible(),
                        input.fullIp(),
                        version)
                != 1) throw error(ErrorCode.VERSION_CONFLICT);
        audit.record(
                actor,
                "WATERMARK_POLICY",
                1L,
                "WATERMARK_UPDATE",
                "SUCCESS",
                null,
                context,
                Map.of("visible", input.visible().toString(), "fullIp", input.fullIp().toString()));
        Policy updated = loadPolicyFromDb();
        publishPolicyAfterCommit(updated);
        return updated;
    }

    private void publishPolicyAfterCommit(Policy updated) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            writeCache(updated);
                        }
                    });
            return;
        }
        writeCache(updated);
    }

    private void writeCache(Policy policy) {
        publish(policy, redisProvider == null ? null : redisProvider.getIfAvailable());
    }

    private Policy publish(Policy policy, StringRedisTemplate redis) {
        if (redis != null) {
            try {
                Policy winner =
                        decode(
                                redis.execute(
                                        STORE_POLICY,
                                        List.of(REDIS_KEY),
                                        encode(policy),
                                        policy.version(),
                                        Long.toString(REDIS_TTL.toSeconds())));
                if (winner != null) return remember(winner);
            } catch (RuntimeException ex) {
                LOG.warn(
                        "Watermark cache write failed traceId={} type={}",
                        MDC.get("traceId"),
                        ex.getClass().getSimpleName());
            }
        }
        return remember(policy);
    }

    static String encode(Policy policy) {
        return (policy.visible() ? "1" : "0")
                + "|"
                + (policy.fullIp() ? "1" : "0")
                + "|"
                + policy.version();
    }

    static Policy decode(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 3) return null;
        if ((!"0".equals(parts[0]) && !"1".equals(parts[0]))
                || (!"0".equals(parts[1]) && !"1".equals(parts[1]))) {
            return null;
        }
        String version = parts[2];
        try {
            if (version.startsWith("-") || !Long.toString(Long.parseLong(version)).equals(version))
                return null;
        } catch (NumberFormatException invalid) {
            return null;
        }
        return new Policy("1".equals(parts[0]), "1".equals(parts[1]), version);
    }
}

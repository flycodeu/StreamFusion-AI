package com.streamfusion.platform.monitor.overview.service;

import com.streamfusion.platform.monitor.overview.pojo.vo.MonitorOverviewVo;
import com.streamfusion.platform.system.auth.pojo.dto.SessionPrincipalDto;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Component;

/**
 * Counts active authenticated sessions via bounded Redis SCAN (never KEYS *). Degrades gracefully
 * to UNAVAILABLE when Redis is unreachable or absent in isolated environments.
 */
@Component
public class OnlineSessionCounter {
    private static final Logger LOG = LoggerFactory.getLogger(OnlineSessionCounter.class);
    private static final int SCAN_BATCH_SIZE = 200;
    private static final int MAX_SCAN_KEYS = 2000;
    private static final int MAX_SESSION_INSPECT = 500;
    private static final long MAX_SCAN_MILLIS = 1_500L;
    private static final byte[] SECURITY_CONTEXT_FIELD =
            ("sessionAttr:" + HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY)
                    .getBytes(StandardCharsets.UTF_8);

    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final ObjectProvider<SessionRepository<? extends Session>> sessionRepositoryProvider;
    private final String sessionKeyPrefix;

    public OnlineSessionCounter(
            ObjectProvider<StringRedisTemplate> redisProvider,
            ObjectProvider<SessionRepository<? extends Session>> sessionRepositoryProvider,
            @Value("${spring.session.redis.namespace:streamfusion:test:session:v2}")
                    String sessionNamespace) {
        this.redisProvider = redisProvider;
        this.sessionRepositoryProvider = sessionRepositoryProvider;
        this.sessionKeyPrefix = normalizePrefix(sessionNamespace);
    }

    public MonitorOverviewVo.OnlineUsersStats count() {
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            return unavailable();
        }
        try {
            SessionRepository<? extends Session> repository =
                    sessionRepositoryProvider.getIfAvailable();
            return redis.execute((RedisConnection connection) -> scan(connection, repository));
        } catch (RuntimeException ex) {
            LOG.warn(
                    "Monitor overview online session count unavailable traceId={} type={}",
                    MDC.get("traceId"),
                    ex.getClass().getSimpleName());
            return unavailable();
        }
    }

    private MonitorOverviewVo.OnlineUsersStats scan(
            RedisConnection connection, SessionRepository<? extends Session> repository) {
        if (connection == null) {
            return unavailable();
        }
        long deadlineNanos = System.nanoTime() + MAX_SCAN_MILLIS * 1_000_000L;
        int scannedKeys = 0;
        int activeSessions = 0;
        int inspectedSessions = 0;
        boolean truncated = false;
        boolean distinctComplete = repository != null;
        Set<Long> distinctUserIds = new HashSet<>();

        ScanOptions options =
                ScanOptions.scanOptions()
                        .match(sessionKeyPrefix + "*")
                        .count(SCAN_BATCH_SIZE)
                        .build();
        try (Cursor<byte[]> cursor = connection.keyCommands().scan(options)) {
            while (cursor.hasNext()) {
                if (scannedKeys >= MAX_SCAN_KEYS || System.nanoTime() > deadlineNanos) {
                    truncated = true;
                    break;
                }
                byte[] rawKey = cursor.next();
                scannedKeys++;
                if (rawKey == null || rawKey.length == 0) continue;
                String key = new String(rawKey, StandardCharsets.UTF_8);
                if (!key.startsWith(sessionKeyPrefix)) continue;
                String sessionId = key.substring(sessionKeyPrefix.length());
                if (sessionId.isEmpty() || sessionId.indexOf(':') >= 0) continue;
                if (!Boolean.TRUE.equals(
                        connection.hashCommands().hExists(rawKey, SECURITY_CONTEXT_FIELD))) {
                    continue;
                }
                if (repository != null && inspectedSessions < MAX_SESSION_INSPECT) {
                    inspectedSessions++;
                    Long userId = resolveActiveUserId(repository, sessionId);
                    if (userId != null) {
                        activeSessions++;
                        distinctUserIds.add(userId);
                    }
                } else {
                    activeSessions++;
                    distinctComplete = false;
                }
            }
        }
        Integer distinctCount = distinctComplete ? distinctUserIds.size() : null;
        String status = truncated ? "TRUNCATED" : "READY";
        return new MonitorOverviewVo.OnlineUsersStats(
                status, activeSessions, distinctCount, truncated);
    }

    private static Long resolveActiveUserId(
            SessionRepository<? extends Session> repository, String sessionId) {
        try {
            Session session = repository.findById(sessionId);
            if (session == null || session.isExpired()) return null;
            Object attr =
                    session.getAttribute(
                            HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
            if (!(attr instanceof SecurityContext context)) return null;
            var auth = context.getAuthentication();
            if (auth == null || !auth.isAuthenticated()) return null;
            if (auth.getPrincipal() instanceof SessionPrincipalDto principal) {
                return principal.getUserId();
            }
            return null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String normalizePrefix(String namespace) {
        String base = namespace == null ? "" : namespace.strip();
        while (base.endsWith(":")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.isEmpty() ? "sessions:" : base + ":sessions:";
    }

    private static MonitorOverviewVo.OnlineUsersStats unavailable() {
        return new MonitorOverviewVo.OnlineUsersStats("UNAVAILABLE", null, null, false);
    }
}

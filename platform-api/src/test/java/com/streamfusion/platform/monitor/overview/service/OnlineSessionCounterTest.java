package com.streamfusion.platform.monitor.overview.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.streamfusion.platform.system.auth.pojo.dto.SessionPrincipalDto;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisHashCommands;
import org.springframework.data.redis.connection.RedisKeyCommands;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.MapSession;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;

class OnlineSessionCounterTest {
    private static final String NS = "streamfusion:test:session:v2";
    private static final byte[] SEC_FIELD =
            ("sessionAttr:" + HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY)
                    .getBytes(StandardCharsets.UTF_8);

    @Test
    @SuppressWarnings("unchecked")
    void returnsUnavailableWhenRedisTemplateIsMissingOrFails() {
        ObjectProvider<StringRedisTemplate> emptyRedis = mock(ObjectProvider.class);
        ObjectProvider<SessionRepository<? extends Session>> emptyRepo = mock(ObjectProvider.class);
        var counter = new OnlineSessionCounter(emptyRedis, emptyRepo, NS);
        var unavailable = counter.count();
        assertThat(unavailable.status()).isEqualTo("UNAVAILABLE");
        assertThat(unavailable.activeSessionCount()).isNull();
        assertThat(unavailable.distinctUserCount()).isNull();

        StringRedisTemplate broken = mock(StringRedisTemplate.class);
        when(broken.execute(any(RedisCallback.class)))
                .thenThrow(new IllegalStateException("redis down"));
        when(emptyRedis.getIfAvailable()).thenReturn(broken);
        assertThat(counter.count().status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    @SuppressWarnings("unchecked")
    void countsOnlyAuthenticatedSessionsAndDistinctUsersWhileIgnoringAnonymousAndExpiresKeys() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisConnection connection = mock(RedisConnection.class);
        RedisKeyCommands keyCommands = mock(RedisKeyCommands.class);
        RedisHashCommands hashCommands = mock(RedisHashCommands.class);
        when(connection.keyCommands()).thenReturn(keyCommands);
        when(connection.hashCommands()).thenReturn(hashCommands);
        when(redis.execute(any(RedisCallback.class)))
                .thenAnswer(call -> ((RedisCallback<?>) call.getArgument(0)).doInRedis(connection));

        byte[] s1 = (NS + ":sessions:sess-1").getBytes(StandardCharsets.UTF_8);
        byte[] s2 = (NS + ":sessions:sess-2").getBytes(StandardCharsets.UTF_8);
        byte[] s3 = (NS + ":sessions:sess-3").getBytes(StandardCharsets.UTF_8);
        byte[] anon = (NS + ":sessions:anon-1").getBytes(StandardCharsets.UTF_8);
        byte[] expires = (NS + ":sessions:expires:sess-1").getBytes(StandardCharsets.UTF_8);

        when(keyCommands.scan(any(ScanOptions.class)))
                .thenReturn(cursorOf(List.of(s1, s2, s3, anon, expires)));
        when(hashCommands.hExists(eq(s1), eq(SEC_FIELD))).thenReturn(true);
        when(hashCommands.hExists(eq(s2), eq(SEC_FIELD))).thenReturn(true);
        when(hashCommands.hExists(eq(s3), eq(SEC_FIELD))).thenReturn(true);
        when(hashCommands.hExists(eq(anon), eq(SEC_FIELD))).thenReturn(false);

        SessionRepository<Session> repo = mock(SessionRepository.class);
        when(repo.findById("sess-1")).thenReturn(authSession("sess-1", 1001L));
        when(repo.findById("sess-2")).thenReturn(authSession("sess-2", 1001L));
        when(repo.findById("sess-3")).thenReturn(authSession("sess-3", 1002L));

        ObjectProvider<StringRedisTemplate> redisProvider = mock(ObjectProvider.class);
        ObjectProvider<SessionRepository<? extends Session>> repoProvider =
                mock(ObjectProvider.class);
        when(redisProvider.getIfAvailable()).thenReturn(redis);
        doReturn(repo).when(repoProvider).getIfAvailable();

        var counter = new OnlineSessionCounter(redisProvider, repoProvider, NS);
        var stats = counter.count();
        assertThat(stats.status()).isEqualTo("READY");
        assertThat(stats.activeSessionCount()).isEqualTo(3);
        assertThat(stats.distinctUserCount()).isEqualTo(2);
        assertThat(stats.truncated()).isFalse();
    }

    private static Session authSession(String id, long userId) {
        MapSession session = new MapSession(id);
        var principal = new SessionPrincipalDto(userId, 1L, Instant.now());
        var auth = new UsernamePasswordAuthenticationToken(principal, null, List.of());
        var context = new SecurityContextImpl(auth);
        session.setAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        return session;
    }

    private static Cursor<byte[]> cursorOf(List<byte[]> items) {
        Iterator<byte[]> iterator = items.iterator();
        return new Cursor<>() {
            private boolean closed;
            private long pos;

            @Override
            public long getCursorId() {
                return 0L;
            }

            @Override
            public CursorId getId() {
                return CursorId.initial();
            }

            @Override
            public boolean isClosed() {
                return closed;
            }

            @Override
            public long getPosition() {
                return pos;
            }

            @Override
            public boolean hasNext() {
                return !closed && iterator.hasNext();
            }

            @Override
            public byte[] next() {
                if (!hasNext()) throw new NoSuchElementException();
                pos++;
                return iterator.next();
            }

            @Override
            public void close() {
                closed = true;
            }
        };
    }
}

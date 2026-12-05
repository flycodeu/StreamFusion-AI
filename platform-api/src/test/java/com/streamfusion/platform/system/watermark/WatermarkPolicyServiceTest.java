package com.streamfusion.platform.system.watermark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.user.pojo.entity.UserEntity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class WatermarkPolicyServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void readsSharedPolicyFromRedisBeforeTouchingDatabase() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CurrentUserService current = mock(CurrentUserService.class);
        AccessService access = mock(AccessService.class);
        AccessWriteLock lock = mock(AccessWriteLock.class);
        AuditService audit = mock(AuditService.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);

        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(WatermarkPolicyService.REDIS_KEY)).thenReturn("1|1|9");

        var service = new WatermarkPolicyService(jdbc, current, access, lock, audit, provider);
        var display = service.display("operator01", "10.0.0.8");

        assertThat(display.text()).isEqualTo("operator01 · 10.0.0.8");
        assertThat(display.version()).isEqualTo("9");
        verify(jdbc, never()).queryForObject(anyString(), any(RowMapper.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void fallsBackToShortLocalCacheWhenRedisReadThrows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CurrentUserService current = mock(CurrentUserService.class);
        AccessService access = mock(AccessService.class);
        AccessWriteLock lock = mock(AccessWriteLock.class);
        AuditService audit = mock(AuditService.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);

        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(WatermarkPolicyService.REDIS_KEY))
                .thenThrow(new IllegalStateException("redis down"));
        when(jdbc.queryForObject(anyString(), any(RowMapper.class)))
                .thenReturn(new WatermarkPolicyService.Policy(true, false, "3"));

        var service = new WatermarkPolicyService(jdbc, current, access, lock, audit, provider);
        assertThat(service.display("alice", "192.168.1.5").text())
                .isEqualTo("alice · 192.168.1.xxx");
        assertThat(service.display("alice", "192.168.1.5").version()).isEqualTo("3");
        // Second call within 5s fallback window hits local snapshot without re-querying DB.
        verify(jdbc).queryForObject(anyString(), any(RowMapper.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void saveUpdatesSharedRedisCacheAndInvalidateClearsIt() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CurrentUserService current = mock(CurrentUserService.class);
        AccessService access = mock(AccessService.class);
        AccessWriteLock lock = mock(AccessWriteLock.class);
        AuditService audit = mock(AuditService.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);

        var actor = new UserEntity();
        actor.setId(1L);
        when(lock.acquire()).thenReturn(true);
        when(current.requireNormal()).thenReturn(actor);
        when(access.hasModuleAccess(1L, "watermark")).thenReturn(true);
        when(jdbc.update(anyString(), anyBoolean(), anyBoolean(), anyLong())).thenReturn(1);
        when(jdbc.queryForObject(anyString(), any(RowMapper.class)))
                .thenReturn(new WatermarkPolicyService.Policy(false, true, "4"));
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForValue()).thenReturn(values);

        var service = new WatermarkPolicyService(jdbc, current, access, lock, audit, provider);
        var saved =
                service.save(
                        new WatermarkPolicyService.Command(false, true, "3"),
                        new AuditContextDto("127.0.0.1", "Vitest"));

        assertThat(saved).isEqualTo(new WatermarkPolicyService.Policy(false, true, "4"));
        verify(redis)
                .execute(
                        WatermarkPolicyService.STORE_POLICY,
                        List.of(WatermarkPolicyService.REDIS_KEY),
                        "0|1|4",
                        "4",
                        "300");
        when(values.get(WatermarkPolicyService.REDIS_KEY)).thenReturn("1|1|3");
        assertThat(service.policy()).isEqualTo(saved);

        service.invalidateCache();
        verify(redis).delete(WatermarkPolicyService.REDIS_KEY);
    }
}

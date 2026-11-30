package com.streamfusion.platform.common.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.config.AuthProperties;
import com.streamfusion.platform.system.auth.pojo.dto.SessionPrincipalDto;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.user.pojo.entity.UserEntity;
import com.streamfusion.platform.system.user.service.UserService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class CommonUtilsTest {
    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void sqlPatternsEscapesWildcardsAndHandlesNull() {
        assertThat(SqlPatterns.escapeLike(null)).isNull();
        assertThat(SqlPatterns.containsPattern(null)).isNull();
        assertThat(SqlPatterns.escapeLike("a!b%c_d")).isEqualTo("a!!b!%c!_d");
        assertThat(SqlPatterns.containsPattern("100%_ok!")).isEqualTo("%100!%!_ok!!%");
    }

    @Test
    void platformTimeConvertsShanghaiLocalDateTimeAndClockConsistently() {
        assertThat(PlatformTime.toInstant(null)).isNull();
        assertThat(PlatformTime.ofInstant(null)).isNull();
        assertThat(PlatformTime.toInstant(LocalDateTime.of(2026, 11, 27, 8, 0)))
                .isEqualTo(Instant.parse("2026-11-27T00:00:00Z"));
        assertThat(PlatformTime.ofInstant(Instant.parse("2026-11-27T00:00:00Z")))
                .isEqualTo(LocalDateTime.of(2026, 11, 27, 8, 0));
        Clock fixed = Clock.fixed(Instant.parse("2026-11-27T04:30:00.123456Z"), ZoneOffset.UTC);
        assertThat(PlatformTime.now(fixed))
                .isEqualTo(LocalDateTime.of(2026, 11, 27, 12, 30, 0, 123_456_000));
        assertThat(PlatformTime.nowMillis(fixed))
                .isEqualTo(LocalDateTime.of(2026, 11, 27, 12, 30, 0, 123_000_000));
    }

    @Test
    void entryUserCacheNeverLeaksIntoActiveTransactions() {
        UserService users = mock(UserService.class);
        AccessService access = mock(AccessService.class);
        AuthProperties props = mock(AuthProperties.class);
        when(props.absoluteTimeout()).thenReturn(Duration.ofHours(8));
        Clock clock = Clock.fixed(Instant.parse("2026-11-27T05:00:00Z"), ZoneOffset.UTC);
        CurrentUserService current = new CurrentUserService(users, access, props, clock);

        var principal = new SessionPrincipalDto(1001L, 3L, Instant.parse("2026-11-27T04:00:00Z"));
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(principal, null, List.of()));

        var request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        var preTxUser = new UserEntity();
        preTxUser.setId(1001L);
        preTxUser.setStatus(1);
        preTxUser.setSessionVersion(3L);

        // 1. Pre-transaction interceptor call consumes entryUser once without hitting DB
        current.offerEntryUser(request, preTxUser);
        assertThat(current.requireUser()).isSameAs(preTxUser);
        verifyNoInteractions(users);

        // 2. When a transaction is active (e.g. GET /auth/me), entryUser is discarded & DB queried
        var txUser = new UserEntity();
        txUser.setId(1001L);
        txUser.setStatus(1);
        txUser.setSessionVersion(3L);
        when(users.getById(1001L)).thenReturn(txUser);

        current.offerEntryUser(request, preTxUser);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThat(current.requireUser()).isSameAs(txUser);
        verify(users).getById(1001L);
    }
}

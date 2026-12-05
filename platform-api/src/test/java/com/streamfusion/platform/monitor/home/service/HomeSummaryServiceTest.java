package com.streamfusion.platform.monitor.home.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.status.query.CameraStatusQueryService;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.media.preview.PreviewLeaseService;
import com.streamfusion.platform.monitor.onlineuser.mapper.OnlineUserMapper;
import com.streamfusion.platform.monitor.overview.mapper.MonitorOverviewMapper;
import com.streamfusion.platform.system.access.pojo.dto.AccessSnapshotDto;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.user.pojo.entity.UserEntity;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class HomeSummaryServiceTest {
    private final Clock clock =
            Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), PlatformTime.ZONE);

    @Test
    void trimsUnauthorizedSectionsAndIsolatesIndividualFailures() {
        var currentUser = mock(CurrentUserService.class);
        var access = mock(AccessService.class);
        var cameraAccess = mock(CameraAccessService.class);
        var cameraStatus = mock(CameraStatusQueryService.class);
        var overviewMapper = mock(MonitorOverviewMapper.class);
        var previewLeases = mock(PreviewLeaseService.class);
        var onlineUsers = mock(OnlineUserMapper.class);

        var user = new UserEntity();
        user.setId(5L);
        when(currentUser.requireNormal()).thenReturn(user);
        when(access.snapshot(5L))
                .thenReturn(new AccessSnapshotDto(List.of(), List.of("camera"), false));
        when(cameraAccess.visibility(any())).thenThrow(new IllegalStateException("db hiccup"));
        when(previewLeases.sessionUsage())
                .thenReturn(new PreviewLeaseService.SessionUsage(16, 4, 0));

        var service =
                new HomeSummaryService(
                        currentUser,
                        access,
                        cameraAccess,
                        cameraStatus,
                        overviewMapper,
                        previewLeases,
                        onlineUsers,
                        clock);
        var summary = service.summary();

        assertThat(summary.platform().status()).isEqualTo("UP");
        assertThat(summary.camera().authorized()).isTrue();
        assertThat(summary.camera().status()).isEqualTo("UNAVAILABLE");
        assertThat(summary.preview().authorized()).isTrue();
        assertThat(summary.preview().status()).isEqualTo("READY");
        assertThat(summary.preview().data().occupiedSessions()).isEqualTo(4);
        assertThat(summary.preview().data().availableSessions()).isEqualTo(12);
        assertThat(summary.onlineUsers().authorized()).isFalse();
        assertThat(summary.onlineUsers().status()).isEqualTo("DENIED");
    }

    @Test
    void returnsAllAuthorizedSectionsForSuperAdmin() {
        var currentUser = mock(CurrentUserService.class);
        var access = mock(AccessService.class);
        var cameraAccess = mock(CameraAccessService.class);
        var cameraStatus = mock(CameraStatusQueryService.class);
        var overviewMapper = mock(MonitorOverviewMapper.class);
        var previewLeases = mock(PreviewLeaseService.class);
        var onlineUsers = mock(OnlineUserMapper.class);

        var user = new UserEntity();
        user.setId(1L);
        when(currentUser.requireNormal()).thenReturn(user);
        when(access.snapshot(1L))
                .thenReturn(
                        new AccessSnapshotDto(List.of(), List.of("camera", "online_user"), true));
        var visibility = new CameraAccessService.Visibility(true, 1L, List.of());
        when(cameraAccess.visibility(any())).thenReturn(visibility);
        when(overviewMapper.countVisibleDevices(visibility)).thenReturn(9L);
        when(cameraStatus.countFailedDevices(visibility)).thenReturn(2L);
        when(previewLeases.sessionUsage())
                .thenReturn(new PreviewLeaseService.SessionUsage(8, 2, 0));
        when(onlineUsers.countAllOnline(any())).thenReturn(6L);

        var service =
                new HomeSummaryService(
                        currentUser,
                        access,
                        cameraAccess,
                        cameraStatus,
                        overviewMapper,
                        previewLeases,
                        onlineUsers,
                        clock);
        var summary = service.summary();

        assertThat(summary.camera().data().visibleDevices()).isEqualTo(9L);
        assertThat(summary.camera().data().controlFailedChannels()).isEqualTo(2L);
        assertThat(summary.onlineUsers().status()).isEqualTo("READY");
        assertThat(summary.onlineUsers().data().onlineCount()).isEqualTo(6L);
    }
}

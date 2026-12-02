package com.streamfusion.platform.monitor.overview.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.audit.pojo.vo.AuditReferenceVo;
import com.streamfusion.platform.audit.service.AuditChanges;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.status.probe.CameraRtspTargetService;
import com.streamfusion.platform.media.preview.PreviewLeaseService;
import com.streamfusion.platform.media.preview.PreviewModels;
import com.streamfusion.platform.media.preview.node.service.PreviewNodeManager;
import com.streamfusion.platform.media.preview.node.service.PreviewScheduler;
import com.streamfusion.platform.monitor.overview.mapper.MonitorOverviewMapper;
import com.streamfusion.platform.monitor.overview.mapper.MonitorOverviewRows;
import com.streamfusion.platform.monitor.overview.pojo.vo.MonitorOverviewVo;
import com.streamfusion.platform.monitor.security.SecurityMonitor;
import com.streamfusion.platform.monitor.server.pojo.vo.ServerSnapshotVo;
import com.streamfusion.platform.monitor.server.service.ServerMonitorService;
import com.streamfusion.platform.storage.configuration.service.StorageOverviewService;
import com.streamfusion.platform.system.access.pojo.dto.AccessSnapshotDto;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.user.pojo.entity.UserEntity;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class MonitorOverviewServiceTest {
    @Test
    void overlapsHostSnapshotStartWithLocalQueriesAndIsolatesSingleSectionFailure() {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        AccessService accessService = mock(AccessService.class);
        ServerMonitorService serverMonitor = mock(ServerMonitorService.class);
        PreviewLeaseService previewLeases = mock(PreviewLeaseService.class);
        PreviewNodeManager previewNodeManager = mock(PreviewNodeManager.class);
        PreviewScheduler previewScheduler = mock(PreviewScheduler.class);
        StorageOverviewService storageOverview = mock(StorageOverviewService.class);
        CameraAccessService cameraAccess = mock(CameraAccessService.class);
        CameraRtspTargetService rtspTargets = mock(CameraRtspTargetService.class);
        SecurityMonitor securityMonitor = mock(SecurityMonitor.class);
        OnlineSessionCounter onlineSessionCounter = mock(OnlineSessionCounter.class);
        AuditChanges auditChanges = new AuditChanges(new ObjectMapper());
        MonitorOverviewMapper mapper = mock(MonitorOverviewMapper.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);

        UserEntity admin = new UserEntity();
        admin.setId(100L);
        when(currentUser.requireNormal()).thenReturn(admin);
        when(accessService.snapshot(100L))
                .thenReturn(new AccessSnapshotDto(List.of(), List.of(), true));

        List<String> order = new ArrayList<>();
        when(serverMonitor.snapshot())
                .thenAnswer(
                        call -> {
                            order.add("system:start");
                            return CompletableFuture.completedFuture(
                                    new ServerSnapshotVo(
                                            clock.instant(),
                                            false,
                                            "READY",
                                            null,
                                            null,
                                            List.of(),
                                            "UNAVAILABLE",
                                            List.of()));
                        });
        when(serverMonitor.recentTrend())
                .thenAnswer(
                        call -> {
                            order.add("system:finish");
                            return List.of();
                        });
        when(previewLeases.capacity())
                .thenAnswer(
                        call -> {
                            order.add("preview");
                            return new PreviewModels.Capacity(
                                    64, 2, 0, 64, 1, true, clock.instant());
                        });
        when(previewNodeManager.statuses(previewScheduler)).thenReturn(List.of());

        // Storage throws an unexpected DB exception — must be isolated to UNAVAILABLE.
        when(storageOverview.snapshot()).thenThrow(new RuntimeException("storage db error"));

        when(cameraAccess.visibility(any()))
                .thenReturn(new CameraAccessService.Visibility(true, 100L, List.of()));
        when(rtspTargets.upstreamKinds()).thenReturn(List.of());
        when(mapper.channelLifecycleCounts(any())).thenReturn(List.of());
        when(mapper.channelObservationCounts(any(), any())).thenReturn(List.of());
        when(mapper.deviceBrandCounts(any())).thenReturn(List.of());
        when(mapper.deviceAccessCategoryCounts(any())).thenReturn(List.of());
        when(mapper.todayOperationCounts(any())).thenReturn(List.of());
        when(mapper.dailyOperationCounts(any())).thenReturn(List.of());
        when(mapper.dailyLoginCounts(any())).thenReturn(List.of());
        when(mapper.topOperationTargetTypes(any(), anyInt())).thenReturn(List.of());

        var snapshotFailure = new MonitorOverviewRows.FailureRow();
        snapshotFailure.setId(901L);
        snapshotFailure.setActorId(42L);
        snapshotFailure.setAction("DELETE");
        snapshotFailure.setTargetType("USER");
        snapshotFailure.setResult("DENIED");
        snapshotFailure.setReasonCode("FORBIDDEN");
        snapshotFailure.setActorName("改名后当前昵称");
        snapshotFailure.setChanges(
                auditChanges.write(
                        Map.of(),
                        new AuditReferenceVo("42", "USER", "操作时历史姓名", "old_ops", "SNAPSHOT"),
                        null,
                        Map.of()));
        snapshotFailure.setCreatedAt(LocalDateTime.of(2026, 12, 1, 20, 0));

        var fallbackFailure = new MonitorOverviewRows.FailureRow();
        fallbackFailure.setId(902L);
        fallbackFailure.setActorId(43L);
        fallbackFailure.setAction("UPDATE");
        fallbackFailure.setTargetType("ROLE");
        fallbackFailure.setResult("FAILURE");
        fallbackFailure.setReasonCode("VERSION_CONFLICT");
        fallbackFailure.setActorName("当前回退昵称");
        fallbackFailure.setCreatedAt(LocalDateTime.of(2026, 12, 1, 19, 30));

        when(mapper.recentOperationFailures(anyInt()))
                .thenReturn(List.of(snapshotFailure, fallbackFailure));
        when(securityMonitor.feed())
                .thenReturn(
                        new SecurityMonitor.Feed(
                                true, "inst", 0L, 0, 600, 600, 0L, 0L, 0L, 0L, true));
        when(onlineSessionCounter.count())
                .thenReturn(new MonitorOverviewVo.OnlineUsersStats("READY", 3, 2, false));

        var runtimeSections =
                new MonitorOverviewRuntimeSections(
                        serverMonitor,
                        previewLeases,
                        previewNodeManager,
                        previewScheduler,
                        storageOverview);
        var businessSections =
                new MonitorOverviewBusinessSections(
                        cameraAccess,
                        rtspTargets,
                        securityMonitor,
                        onlineSessionCounter,
                        auditChanges,
                        mapper,
                        clock);
        var service =
                new MonitorOverviewService(
                        currentUser, accessService, runtimeSections, businessSections, clock);

        var result = service.overview(7);
        assertThat(order).containsExactly("system:start", "preview", "system:finish");
        assertThat(result.overallStatus()).isEqualTo("DEGRADED");
        assertThat(result.storage().authorized()).isTrue();
        assertThat(result.storage().status()).isEqualTo("UNAVAILABLE");
        assertThat(result.storage().reasonCode()).isEqualTo("SECTION_QUERY_FAILED");
        assertThat(result.storage().data()).isNull();

        assertThat(result.system().status()).isEqualTo("READY");
        assertThat(result.preview().status()).isEqualTo("READY");
        assertThat(result.preview().data().capacity().occupiedSessions()).isEqualTo(2);
        assertThat(result.camera().status()).isEqualTo("READY");
        assertThat(result.operations().status()).isEqualTo("READY");
        assertThat(result.operations().data().dailyTrend()).hasSize(7);
        assertThat(result.operations().data().recentFailures())
                .extracting(MonitorOverviewVo.FailureItem::actorName)
                .containsExactly("操作时历史姓名", "当前回退昵称");
        assertThat(result.governance().status()).isEqualTo("READY");
        assertThat(result.governance().data().onlineUsers().activeSessionCount()).isEqualTo(3);
    }
}

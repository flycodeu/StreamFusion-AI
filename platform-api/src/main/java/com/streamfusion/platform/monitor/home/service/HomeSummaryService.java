package com.streamfusion.platform.monitor.home.service;

import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.status.query.CameraStatusQueryService;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.media.preview.PreviewLeaseService;
import com.streamfusion.platform.monitor.home.pojo.vo.HomeSummaryVo;
import com.streamfusion.platform.monitor.onlineuser.mapper.OnlineUserMapper;
import com.streamfusion.platform.monitor.overview.mapper.MonitorOverviewMapper;
import com.streamfusion.platform.system.access.pojo.dto.AccessSnapshotDto;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class HomeSummaryService {
    private static final Logger LOG = LoggerFactory.getLogger(HomeSummaryService.class);

    private final CurrentUserService currentUser;
    private final AccessService accessService;
    private final CameraAccessService cameraAccess;
    private final CameraStatusQueryService cameraStatus;
    private final MonitorOverviewMapper overviewMapper;
    private final PreviewLeaseService previewLeases;
    private final OnlineUserMapper onlineUserMapper;
    private final Clock clock;

    @Transactional(readOnly = true)
    public HomeSummaryVo summary() {
        var user = currentUser.requireNormal();
        AccessSnapshotDto snapshot = accessService.snapshot(user.getId());
        boolean superAdmin = snapshot.isSuperAdmin();
        Set<String> modules = Set.copyOf(snapshot.getModules());

        boolean canCamera = modules.contains("camera");
        boolean canServer = modules.contains("server");
        boolean canOnlineUsers =
                modules.contains("online_user") || modules.contains("monitor_overview");

        var cameraSection =
                canCamera
                        ? isolate("camera", () -> loadCamera(user.getId(), superAdmin))
                        : HomeSummaryVo.Section.<HomeSummaryVo.CameraSummary>denied();
        var previewSection =
                (canCamera || canServer)
                        ? isolate("preview", this::loadPreview)
                        : HomeSummaryVo.Section.<HomeSummaryVo.PreviewSummary>denied();
        var onlineUsersSection =
                canOnlineUsers
                        ? isolate("onlineUsers", this::loadOnlineUsers)
                        : HomeSummaryVo.Section.<HomeSummaryVo.OnlineUsersSummary>denied();

        Instant now = clock.instant();
        return new HomeSummaryVo(
                now,
                new HomeSummaryVo.PlatformSection("UP", now),
                cameraSection,
                previewSection,
                onlineUsersSection);
    }

    private HomeSummaryVo.Section<HomeSummaryVo.CameraSummary> loadCamera(
            long userId, boolean superAdmin) {
        var visibility = cameraAccess.visibility(new CameraAccessService.Actor(userId, superAdmin));
        long visibleDevices = overviewMapper.countVisibleDevices(visibility);
        long failed = cameraStatus.countFailedDevices(visibility);
        return HomeSummaryVo.Section.ready(new HomeSummaryVo.CameraSummary(visibleDevices, failed));
    }

    private HomeSummaryVo.Section<HomeSummaryVo.PreviewSummary> loadPreview() {
        var cap = previewLeases.sessionUsage();
        int available = Math.max(0, cap.maxSessions() - cap.occupiedSessions());
        return HomeSummaryVo.Section.ready(
                new HomeSummaryVo.PreviewSummary(
                        cap.occupiedSessions(), cap.maxSessions(), available));
    }

    private HomeSummaryVo.Section<HomeSummaryVo.OnlineUsersSummary> loadOnlineUsers() {
        long count = onlineUserMapper.countAllOnline(PlatformTime.now(clock));
        return HomeSummaryVo.Section.ready(new HomeSummaryVo.OnlineUsersSummary(count));
    }

    private <T> HomeSummaryVo.Section<T> isolate(
            String sectionName, Supplier<HomeSummaryVo.Section<T>> loader) {
        try {
            return loader.get();
        } catch (RuntimeException ex) {
            LOG.warn(
                    "Home summary section failed section={} traceId={} type={}",
                    sectionName,
                    MDC.get("traceId"),
                    ex.getClass().getSimpleName());
            return HomeSummaryVo.Section.unavailable("SECTION_QUERY_FAILED");
        }
    }
}

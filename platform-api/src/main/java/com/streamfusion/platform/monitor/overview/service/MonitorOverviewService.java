package com.streamfusion.platform.monitor.overview.service;

import com.streamfusion.platform.monitor.overview.pojo.vo.MonitorOverviewVo;
import com.streamfusion.platform.monitor.server.pojo.vo.ServerSnapshotVo;
import com.streamfusion.platform.system.access.pojo.dto.AccessSnapshotDto;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/**
 * Orchestrates read-only platform overview metrics with per-section module authorization trimming,
 * overlapped async host sampling, and local fault isolation.
 */
@Service
@RequiredArgsConstructor
public class MonitorOverviewService {
    private static final Logger LOG = LoggerFactory.getLogger(MonitorOverviewService.class);

    private final CurrentUserService currentUser;
    private final AccessService accessService;
    private final MonitorOverviewRuntimeSections runtimeSections;
    private final MonitorOverviewBusinessSections businessSections;
    private final Clock clock;

    public MonitorOverviewVo overview(int days) {
        var user = currentUser.requireNormal();
        AccessSnapshotDto snapshot = accessService.snapshot(user.getId());
        boolean superAdmin = snapshot.isSuperAdmin();
        Set<String> modules = Set.copyOf(snapshot.getModules());

        boolean canServer = superAdmin || modules.contains("server");
        boolean canCamera = superAdmin || modules.contains("camera");
        boolean canStorage = superAdmin || modules.contains("storage");
        boolean canAudit = superAdmin || modules.contains("audit");
        boolean canUser = superAdmin || modules.contains("user");
        boolean canRole = superAdmin || modules.contains("role");
        boolean canMenu = superAdmin || modules.contains("menu");
        boolean canDepartment = superAdmin || modules.contains("department");
        boolean canCameraScope = superAdmin || modules.contains("camera_scope");
        boolean canGovernance =
                canUser || canRole || canMenu || canDepartment || canCameraScope || canAudit;

        // Start host/JVM snapshot collection first so its ~1s CPU window overlaps with SQL/Redis
        // reads.
        CompletableFuture<ServerSnapshotVo> pendingSystem = null;
        boolean systemStartFailed = false;
        if (canServer) {
            try {
                pendingSystem = runtimeSections.beginSystemSnapshot();
            } catch (RuntimeException ex) {
                systemStartFailed = true;
                LOG.warn(
                        "Monitor overview section failed section=system traceId={} type={}",
                        MDC.get("traceId"),
                        ex.getClass().getSimpleName());
            }
        }

        var previewSection =
                (canServer || canCamera)
                        ? isolate("preview", () -> runtimeSections.loadPreview(canServer))
                        : MonitorOverviewVo.Section.<MonitorOverviewVo.PreviewOverview>denied();
        var storageSection =
                canStorage
                        ? isolate("storage", runtimeSections::loadStorage)
                        : MonitorOverviewVo.Section.<MonitorOverviewVo.StorageOverview>denied();
        var cameraSection =
                canCamera
                        ? isolate(
                                "camera",
                                () -> businessSections.loadCamera(user.getId(), superAdmin))
                        : MonitorOverviewVo.Section.<MonitorOverviewVo.CameraOverview>denied();
        var operationsSection =
                canAudit
                        ? isolate(
                                "operations",
                                () -> businessSections.loadOperations(days, superAdmin))
                        : MonitorOverviewVo.Section.<MonitorOverviewVo.OperationsOverview>denied();
        var governanceSection =
                canGovernance
                        ? isolate(
                                "governance",
                                () ->
                                        businessSections.loadGovernance(
                                                canUser,
                                                canRole,
                                                canMenu,
                                                canDepartment,
                                                canCameraScope,
                                                canAudit))
                        : MonitorOverviewVo.Section.<MonitorOverviewVo.GovernanceOverview>denied();

        final CompletableFuture<ServerSnapshotVo> systemFuture = pendingSystem;
        var systemSection =
                !canServer
                        ? MonitorOverviewVo.Section.<MonitorOverviewVo.SystemOverview>denied()
                        : systemStartFailed || systemFuture == null
                                ? MonitorOverviewVo.Section
                                        .<MonitorOverviewVo.SystemOverview>unavailable(
                                                "SECTION_QUERY_FAILED")
                                : isolate(
                                        "system", () -> runtimeSections.finishSystem(systemFuture));

        String overallStatus =
                computeOverallStatus(
                        List.of(
                                systemSection,
                                previewSection,
                                storageSection,
                                cameraSection,
                                operationsSection,
                                governanceSection));

        return new MonitorOverviewVo(
                clock.instant(),
                days,
                overallStatus,
                systemSection,
                previewSection,
                storageSection,
                cameraSection,
                operationsSection,
                governanceSection);
    }

    private <T> MonitorOverviewVo.Section<T> isolate(
            String sectionName, Supplier<MonitorOverviewVo.Section<T>> loader) {
        try {
            return loader.get();
        } catch (RuntimeException ex) {
            LOG.warn(
                    "Monitor overview section failed section={} traceId={} type={}",
                    sectionName,
                    MDC.get("traceId"),
                    ex.getClass().getSimpleName());
            return MonitorOverviewVo.Section.unavailable("SECTION_QUERY_FAILED");
        }
    }

    private static String computeOverallStatus(List<MonitorOverviewVo.Section<?>> sections) {
        int authorizedCount = 0;
        int unavailableCount = 0;
        int degradedCount = 0;
        for (var section : sections) {
            if (!section.authorized()) continue;
            authorizedCount++;
            if ("UNAVAILABLE".equals(section.status())) unavailableCount++;
            else if ("DEGRADED".equals(section.status())) degradedCount++;
        }
        if (authorizedCount > 0 && unavailableCount == authorizedCount) return "UNAVAILABLE";
        if (unavailableCount > 0 || degradedCount > 0) return "DEGRADED";
        return "HEALTHY";
    }
}

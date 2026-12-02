package com.streamfusion.platform.monitor.overview.service;

import com.streamfusion.platform.audit.pojo.vo.AuditReferenceVo;
import com.streamfusion.platform.audit.service.AuditChanges;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.status.probe.CameraRtspTargetService;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.monitor.overview.mapper.MonitorOverviewMapper;
import com.streamfusion.platform.monitor.overview.mapper.MonitorOverviewRows;
import com.streamfusion.platform.monitor.overview.pojo.vo.MonitorOverviewVo;
import com.streamfusion.platform.monitor.security.SecurityMonitor;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 业务与治理总览加载器：相机分布、审计与安全态势、账号权限与在线会话统计。 */
@Component
@RequiredArgsConstructor
class MonitorOverviewBusinessSections {
    private static final int MAX_BRAND_BUCKETS = 7;
    private static final int TOP_TARGET_TYPES_LIMIT = 6;
    private static final int RECENT_FAILURES_LIMIT = 5;

    private final CameraAccessService cameraAccess;
    private final CameraRtspTargetService rtspTargets;
    private final SecurityMonitor securityMonitor;
    private final OnlineSessionCounter onlineSessionCounter;
    private final AuditChanges auditChanges;
    private final MonitorOverviewMapper mapper;
    private final Clock clock;

    MonitorOverviewVo.Section<MonitorOverviewVo.CameraOverview> loadCamera(
            long userId, boolean superAdmin) {
        var actor = new CameraAccessService.Actor(userId, superAdmin);
        var visibility = cameraAccess.visibility(actor);

        long deviceCount = mapper.countVisibleDevices(visibility);
        long channelCount = mapper.countVisibleChannels(visibility);
        long groupCount = mapper.countVisibleGroups(visibility);

        Map<String, Long> lifecycleMap = toCountMap(mapper.channelLifecycleCounts(visibility));
        var lifecycle =
                new MonitorOverviewVo.LifecycleCounts(
                        lifecycleMap.getOrDefault("ENABLED", 0L),
                        lifecycleMap.getOrDefault("DISABLED", 0L),
                        lifecycleMap.getOrDefault("PENDING_ASSIGNMENT", 0L));

        var obsRows = mapper.channelObservationCounts(visibility, rtspTargets.upstreamKinds());
        long accessible = 0L;
        long failed = 0L;
        long unsupported = 0L;
        long neverChecked = 0L;
        LocalDateTime latestObserved = null;
        for (var row : obsRows) {
            String key = row.getLabel() == null ? "NEVER" : row.getLabel();
            switch (key) {
                case "ACCESSIBLE" -> accessible += row.getTotal();
                case "FAILED" -> failed += row.getTotal();
                case "UNSUPPORTED" -> unsupported += row.getTotal();
                default -> neverChecked += row.getTotal();
            }
            if (row.getLatestObservedAt() != null
                    && (latestObserved == null
                            || row.getLatestObservedAt().isAfter(latestObserved))) {
                latestObserved = row.getLatestObservedAt();
            }
        }
        var observation =
                new MonitorOverviewVo.ObservationCounts(
                        "CONTROL",
                        accessible,
                        failed,
                        unsupported,
                        neverChecked,
                        PlatformTime.toInstant(latestObserved));

        List<MonitorOverviewVo.NameCount> brands =
                collapseTopBrands(mapper.deviceBrandCounts(visibility));
        List<MonitorOverviewVo.NameCount> categories =
                mapper.deviceAccessCategoryCounts(visibility).stream()
                        .map(r -> new MonitorOverviewVo.NameCount(r.getLabel(), r.getTotal()))
                        .toList();

        var data =
                new MonitorOverviewVo.CameraOverview(
                        !superAdmin,
                        deviceCount,
                        channelCount,
                        groupCount,
                        lifecycle,
                        observation,
                        brands,
                        categories);
        return failed > 0
                ? MonitorOverviewVo.Section.degraded("CAMERA_OBSERVATION_FAILED", data)
                : MonitorOverviewVo.Section.ready(data);
    }

    MonitorOverviewVo.Section<MonitorOverviewVo.OperationsOverview> loadOperations(
            int days, boolean superAdmin) {
        LocalDate today = PlatformTime.now(clock).toLocalDate();
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDate windowStartDate = today.minusDays(days - 1L);
        LocalDateTime windowStart = windowStartDate.atStartOfDay();

        Map<String, Long> todayOpsMap = toCountMap(mapper.todayOperationCounts(todayStart));
        long success = todayOpsMap.getOrDefault("SUCCESS", 0L);
        long failure = todayOpsMap.getOrDefault("FAILURE", 0L);
        long denied = todayOpsMap.getOrDefault("DENIED", 0L);
        var todayOps =
                new MonitorOverviewVo.TodayOperations(
                        success + failure + denied, success, failure, denied);

        long todayLogins = mapper.countLoginsSince(todayStart);
        long activeIpBlocks = mapper.countActiveIpBlocks();
        Integer securityAlertCount = superAdmin ? securityMonitor.feed().retainedAlerts() : null;

        Map<LocalDate, long[]> opByDay = new HashMap<>();
        for (var row : mapper.dailyOperationCounts(windowStart)) {
            if (row.getStatDate() == null) continue;
            long[] bucket = opByDay.computeIfAbsent(row.getStatDate(), k -> new long[3]);
            if ("SUCCESS".equals(row.getResult())) bucket[0] += row.getTotal();
            else if ("FAILURE".equals(row.getResult())) bucket[1] += row.getTotal();
            else if ("DENIED".equals(row.getResult())) bucket[2] += row.getTotal();
        }
        Map<LocalDate, Long> loginByDay = new HashMap<>();
        for (var row : mapper.dailyLoginCounts(windowStart)) {
            if (row.getStatDate() != null) loginByDay.put(row.getStatDate(), row.getTotal());
        }

        List<MonitorOverviewVo.DailyTrendPoint> trend = new ArrayList<>(days);
        for (int i = 0; i < days; i++) {
            LocalDate day = windowStartDate.plusDays(i);
            long[] bucket = opByDay.getOrDefault(day, new long[3]);
            trend.add(
                    new MonitorOverviewVo.DailyTrendPoint(
                            day.toString(),
                            bucket[0],
                            bucket[1],
                            bucket[2],
                            loginByDay.getOrDefault(day, 0L)));
        }

        List<MonitorOverviewVo.NameCount> topTargets =
                mapper.topOperationTargetTypes(windowStart, TOP_TARGET_TYPES_LIMIT).stream()
                        .map(r -> new MonitorOverviewVo.NameCount(r.getLabel(), r.getTotal()))
                        .toList();

        List<MonitorOverviewVo.FailureItem> failures =
                mapper.recentOperationFailures(RECENT_FAILURES_LIMIT).stream()
                        .map(
                                row ->
                                        new MonitorOverviewVo.FailureItem(
                                                row.getId() == null ? null : row.getId().toString(),
                                                row.getAction(),
                                                row.getTargetType(),
                                                row.getResult(),
                                                row.getReasonCode(),
                                                resolveActorName(row),
                                                PlatformTime.toInstant(row.getCreatedAt())))
                        .toList();

        var data =
                new MonitorOverviewVo.OperationsOverview(
                        todayOps,
                        todayLogins,
                        activeIpBlocks,
                        securityAlertCount,
                        trend,
                        topTargets,
                        failures);
        boolean attention =
                activeIpBlocks > 0 || (securityAlertCount != null && securityAlertCount > 0);
        return attention
                ? MonitorOverviewVo.Section.degraded("SECURITY_ATTENTION", data)
                : MonitorOverviewVo.Section.ready(data);
    }

    MonitorOverviewVo.Section<MonitorOverviewVo.GovernanceOverview> loadGovernance(
            boolean canUser,
            boolean canRole,
            boolean canMenu,
            boolean canDepartment,
            boolean canCameraScope,
            boolean canAudit) {
        MonitorOverviewVo.UserStats users = null;
        if (canUser) {
            var row = mapper.userCounts(PlatformTime.now(clock));
            users =
                    row == null
                            ? new MonitorOverviewVo.UserStats(0, 0, 0, 0, 0)
                            : new MonitorOverviewVo.UserStats(
                                    row.getTotal(),
                                    row.getEnabled(),
                                    row.getPendingPassword(),
                                    row.getDisabled(),
                                    row.getLocked());
        }

        Long departmentCount = canDepartment ? mapper.countDepartments() : null;

        MonitorOverviewVo.PermissionStats permissions = null;
        if (canRole || canMenu || canCameraScope) {
            Long roleTotal = null;
            Long roleEnabled = null;
            if (canRole) {
                var row = mapper.roleCounts();
                roleTotal = row == null ? 0L : row.getTotal();
                roleEnabled = row == null ? 0L : row.getEnabled();
            }
            Long enabledPages = null;
            Long totalPages = null;
            if (canMenu) {
                var row = mapper.menuPageCounts();
                totalPages = row == null ? 0L : row.getTotal();
                enabledPages = row == null ? 0L : row.getEnabled();
            }
            Long scopeAccounts = canCameraScope ? mapper.countCameraScopeAccounts() : null;
            permissions =
                    new MonitorOverviewVo.PermissionStats(
                            roleTotal, roleEnabled, enabledPages, totalPages, scopeAccounts);
        }

        MonitorOverviewVo.OnlineUsersStats onlineUsers =
                (canUser || canAudit) ? onlineSessionCounter.count() : null;

        var data =
                new MonitorOverviewVo.GovernanceOverview(
                        users, departmentCount, permissions, onlineUsers);
        if (onlineUsers != null && "UNAVAILABLE".equals(onlineUsers.status())) {
            return MonitorOverviewVo.Section.degraded("ONLINE_USERS_UNAVAILABLE", data);
        }
        return MonitorOverviewVo.Section.ready(data);
    }

    private String resolveActorName(MonitorOverviewRows.FailureRow row) {
        if (row.getActorId() != null && row.getChanges() != null) {
            AuditReferenceVo snapshot = auditChanges.read(row.getChanges()).actor();
            if (snapshot != null
                    && "USER".equals(snapshot.type())
                    && row.getActorId().toString().equals(snapshot.id())) {
                if (snapshot.name() != null && !snapshot.name().isBlank()) return snapshot.name();
                if (snapshot.code() != null && !snapshot.code().isBlank()) return snapshot.code();
            }
        }
        return row.getActorName();
    }

    private static Map<String, Long> toCountMap(List<MonitorOverviewRows.LabelCount> rows) {
        Map<String, Long> map = new HashMap<>();
        if (rows == null) return map;
        for (var row : rows) {
            if (row.getLabel() != null) {
                map.merge(row.getLabel(), row.getTotal(), Long::sum);
            }
        }
        return map;
    }

    private static List<MonitorOverviewVo.NameCount> collapseTopBrands(
            List<MonitorOverviewRows.LabelCount> rows) {
        if (rows == null || rows.isEmpty()) return List.of();
        if (rows.size() <= MAX_BRAND_BUCKETS + 1) {
            return rows.stream()
                    .map(r -> new MonitorOverviewVo.NameCount(r.getLabel(), r.getTotal()))
                    .toList();
        }
        List<MonitorOverviewVo.NameCount> result = new ArrayList<>(MAX_BRAND_BUCKETS + 1);
        long otherTotal = 0L;
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (i < MAX_BRAND_BUCKETS) {
                result.add(new MonitorOverviewVo.NameCount(row.getLabel(), row.getTotal()));
            } else {
                otherTotal += row.getTotal();
            }
        }
        if (otherTotal > 0) {
            result.add(new MonitorOverviewVo.NameCount("OTHER", otherTotal));
        }
        return result;
    }
}

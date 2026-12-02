package com.streamfusion.platform.monitor.overview.service;

import com.streamfusion.platform.media.preview.PreviewLeaseService;
import com.streamfusion.platform.media.preview.node.service.PreviewNodeManager;
import com.streamfusion.platform.media.preview.node.service.PreviewScheduler;
import com.streamfusion.platform.monitor.overview.pojo.vo.MonitorOverviewVo;
import com.streamfusion.platform.monitor.server.pojo.vo.ServerSnapshotVo;
import com.streamfusion.platform.monitor.server.service.ServerMonitorService;
import com.streamfusion.platform.storage.configuration.service.StorageOverviewService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/** 基础设施与运行态总览加载器：主机/JVM、预览与 ZLM 节点、图床/存储实例只读汇总。 */
@Component
@RequiredArgsConstructor
class MonitorOverviewRuntimeSections {
    private static final Logger LOG = LoggerFactory.getLogger(MonitorOverviewRuntimeSections.class);
    private static final long SERVER_SNAPSHOT_WAIT_SECONDS = 7L;

    private final ServerMonitorService serverMonitor;
    private final PreviewLeaseService previewLeases;
    private final PreviewNodeManager previewNodeManager;
    private final PreviewScheduler previewScheduler;
    private final StorageOverviewService storageOverview;

    CompletableFuture<ServerSnapshotVo> beginSystemSnapshot() {
        return serverMonitor.snapshot();
    }

    MonitorOverviewVo.Section<MonitorOverviewVo.SystemOverview> finishSystem(
            CompletableFuture<ServerSnapshotVo> pending) {
        ServerSnapshotVo snap;
        try {
            snap = pending.get(SERVER_SNAPSHOT_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return MonitorOverviewVo.Section.unavailable("SERVER_SNAPSHOT_INTERRUPTED");
        } catch (Exception ex) {
            LOG.warn(
                    "Monitor overview server snapshot timed out or failed traceId={} type={}",
                    MDC.get("traceId"),
                    ex.getClass().getSimpleName());
            return MonitorOverviewVo.Section.unavailable("SERVER_SNAPSHOT_TIMEOUT");
        }

        List<ServerSnapshotVo.ProjectService> services =
                snap.services() == null ? List.of() : snap.services();
        int healthy = 0;
        int unhealthy = 0;
        int notConfigured = 0;
        for (var service : services) {
            String st = service.status();
            if ("RUNNING".equals(st) || "REACHABLE".equals(st)) {
                healthy++;
            } else if ("NOT_CONFIGURED".equals(st)) {
                notConfigured++;
            } else {
                unhealthy++;
            }
        }
        var summary =
                new MonitorOverviewVo.ServiceSummary(
                        services.size(), healthy, unhealthy, notConfigured);
        var data =
                new MonitorOverviewVo.SystemOverview(
                        snap.sampledAt(),
                        snap.stale(),
                        snap.state(),
                        snap.host(),
                        snap.jvm(),
                        snap.gpuStatus(),
                        snap.gpus() == null ? List.of() : snap.gpus(),
                        services,
                        summary,
                        serverMonitor.recentTrend());
        if (snap.stale() || !"READY".equals(snap.state())) {
            return MonitorOverviewVo.Section.degraded("SERVER_SNAPSHOT_STALE", data);
        }
        if (unhealthy > 0) {
            return MonitorOverviewVo.Section.degraded("SERVICE_UNHEALTHY", data);
        }
        return MonitorOverviewVo.Section.ready(data);
    }

    MonitorOverviewVo.Section<MonitorOverviewVo.PreviewOverview> loadPreview(
            boolean includeNodeDetails) {
        var capacity = previewLeases.capacity();
        if (!includeNodeDetails) {
            var data = new MonitorOverviewVo.PreviewOverview(capacity, false, null, List.of());
            return MonitorOverviewVo.Section.ready(data);
        }
        var rawStatuses = previewNodeManager.statuses(previewScheduler);
        int localCount = 0;
        int managedCount = 0;
        int zlmDirectCount = 0;
        int readyCount = 0;
        int drainingCount = 0;
        int abnormalCount = 0;
        List<MonitorOverviewVo.NodeItem> items = new ArrayList<>(rawStatuses.size());
        for (var status : rawStatuses) {
            switch (status.kind()) {
                case "LOCAL" -> localCount++;
                case "MANAGED" -> managedCount++;
                case "ZLM_DIRECT" -> zlmDirectCount++;
                default -> {}
            }
            if ("DRAINING".equals(status.mode())) {
                drainingCount++;
            }
            boolean ready = "READY".equals(status.state()) && status.reasonCode() == null;
            if (ready) {
                readyCount++;
            } else {
                abnormalCount++;
            }
            var budget = status.budget();
            var usage = status.usage();
            items.add(
                    new MonitorOverviewVo.NodeItem(
                            status.nodeId(),
                            status.name(),
                            status.kind(),
                            status.mode(),
                            status.state(),
                            status.reasonCode(),
                            usage == null ? 0 : usage.viewers(),
                            budget == null ? 0 : budget.maxViewers(),
                            usage == null ? 0 : usage.transcodes(),
                            budget == null ? 0 : budget.maxTranscodes(),
                            usage == null ? 0 : usage.sources(),
                            budget == null ? 0 : budget.maxSources(),
                            status.zlmVersion(),
                            status.observedAt()));
        }
        var nodeSummary =
                new MonitorOverviewVo.NodeSummary(
                        rawStatuses.size(),
                        localCount,
                        managedCount,
                        zlmDirectCount,
                        readyCount,
                        drainingCount,
                        abnormalCount);
        var data = new MonitorOverviewVo.PreviewOverview(capacity, true, nodeSummary, items);
        return abnormalCount > 0
                ? MonitorOverviewVo.Section.degraded("PREVIEW_NODE_ATTENTION", data)
                : MonitorOverviewVo.Section.ready(data);
    }

    MonitorOverviewVo.Section<MonitorOverviewVo.StorageOverview> loadStorage() {
        var snapshot = storageOverview.snapshot();
        List<MonitorOverviewVo.StorageInstanceItem> items =
                snapshot.instances().stream()
                        .map(
                                item ->
                                        new MonitorOverviewVo.StorageInstanceItem(
                                                item.instanceId(),
                                                item.name(),
                                                item.writeEnabled(),
                                                item.accessStatus(),
                                                item.freshness(),
                                                item.scopeCount(),
                                                item.isDefault(),
                                                item.logicalBytes(),
                                                item.visibleObjects(),
                                                item.checkedAt()))
                        .toList();
        var data =
                new MonitorOverviewVo.StorageOverview(
                        snapshot.instanceCount(),
                        snapshot.writableCount(),
                        snapshot.accessibleCount(),
                        snapshot.abnormalCount(),
                        snapshot.uncheckedCount(),
                        snapshot.scopeCount(),
                        snapshot.totalLogicalBytes(),
                        snapshot.totalVisibleObjects(),
                        items);
        return snapshot.abnormalCount() > 0
                ? MonitorOverviewVo.Section.degraded("STORAGE_INSTANCE_ABNORMAL", data)
                : MonitorOverviewVo.Section.ready(data);
    }
}

package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.task.config.AlgorithmNodeProperties;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmNodeMapper;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmNodeMapper.CandidateRow;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeRegistrationDto;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmNodeEntity;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeWatchVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskNodeOptionVo;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.nodes.AlgorithmNodeTokenStore;
import com.streamfusion.platform.nodes.NodeCapability;
import com.streamfusion.platform.nodes.NodeDeletedEvent;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.async.DeferredResult;

@Component
@RequiredArgsConstructor
public class NodeDirectory {
    private static final Duration CAPACITY_COOLDOWN = Duration.ofSeconds(30);
    private static final long WATCH_SERVLET_GRACE_MS = 5000L;

    private final TaskDocuments docs;
    private final Clock clock;
    private final AlgorithmNodeMapper nodeMapper;
    private final TaskAssignmentMapper assignmentMapper;

    private final AlgorithmNodeProperties settings;
    private final AlgorithmNodeTokenStore tokenStore;
    private final Map<String, WatchSlot> watching = new ConcurrentHashMap<>();
    private final Map<String, Instant> capacityCooldowns = new ConcurrentHashMap<>();
    private final ScheduledExecutorService watchTimer =
            Executors.newSingleThreadScheduledExecutor(
                    runnable -> {
                        var thread = new Thread(runnable, "algo-node-watch-timer");
                        thread.setDaemon(true);
                        return thread;
                    });

    private record WatchSlot(
            UUID instance,
            long since,
            String traceId,
            DeferredResult<R<NodeWatchVo>> deferred,
            AtomicReference<ScheduledFuture<?>> timeoutTask) {
        void cancelTimeout() {
            ScheduledFuture<?> future = timeoutTask.getAndSet(null);
            if (future != null) {
                future.cancel(false);
            }
        }
    }

    private R<NodeWatchVo> watchResponse(String traceId, boolean changed, long revision) {
        return new R<>(
                "SUCCESS", "操作成功", new NodeWatchVo(changed, revision), traceId, clock.instant());
    }

    @PreDestroy
    void shutdownWatchTimer() {
        watchTimer.shutdownNow();
        watching.forEach(
                (node, slot) -> {
                    slot.cancelTimeout();
                    slot.deferred().setResult(watchResponse(slot.traceId(), false, slot.since()));
                });
        watching.clear();
    }

    static Integer combineMaxTasks(Integer profileMax, Integer reportedMax) {
        if (profileMax != null && reportedMax != null) {
            return Math.min(profileMax, reportedMax);
        }
        return profileMax != null ? profileMax : reportedMax;
    }

    record Member(
            String id,
            String instance,
            Map<String, String> scenarios,
            String schedulable,
            Integer effectiveMaxTasks,
            int assignedTasks,
            NodeCapability capability,
            boolean capabilityFresh) {
        boolean supports(Requirements needed) {
            if (needed.alarmVideo()
                    && (!capabilityFresh
                            || capability == null
                            || !Boolean.TRUE.equals(capability.alarmVideo()))) return false;
            return needed.scenarios().entrySet().stream()
                    .allMatch(
                            entry -> {
                                String available = scenarios.get(entry.getKey());
                                String revision = entry.getValue();
                                return revision.equals(available)
                                        || ("standard-1".equals(revision)
                                                && "standard-2".equals(available));
                            });
        }

        boolean hasModelAffinity(Map<String, String> required) {
            if (!capabilityFresh
                    || capability == null
                    || capability.models() == null
                    || required.isEmpty()) {
                return false;
            }
            Set<String> covered = new HashSet<>();
            for (var model : capability.models()) {
                if (model != null && model.scenarios() != null) {
                    covered.addAll(model.scenarios());
                }
            }
            return covered.containsAll(required.keySet());
        }

        boolean admitsDispatch(boolean inPlaceReuse) {
            if (!"ACTIVE".equals(schedulable)) {
                return false;
            }
            if (capability != null
                    && capabilityFresh
                    && capability.runtimeState() == NodeCapability.RuntimeState.UNAVAILABLE) {
                return false;
            }
            if (inPlaceReuse) {
                return true;
            }
            if (effectiveMaxTasks != null && assignedTasks >= effectiveMaxTasks) {
                return false;
            }
            if (capability != null
                    && capabilityFresh
                    && (capability.admissionStatus() == NodeCapability.AdmissionStatus.SATURATED
                            || capability.admissionStatus()
                                    == NodeCapability.AdmissionStatus.UNAVAILABLE)) {
                return false;
            }
            return true;
        }

        double dispatchScore(Map<String, String> required) {
            double headroom = 50.0;
            if (capability != null && capabilityFresh && capability.resources() != null) {
                var r = capability.resources();
                double minFree = 100.0;
                boolean anyMetric = false;
                if (r.cpuPercent() != null) {
                    minFree = Math.min(minFree, Math.max(0.0, 100.0 - r.cpuPercent()));
                    anyMetric = true;
                }
                if (r.memoryPercent() != null) {
                    minFree = Math.min(minFree, Math.max(0.0, 100.0 - r.memoryPercent()));
                    anyMetric = true;
                }
                if (r.gpuCount() != null && r.gpuCount() > 0) {
                    if (r.gpuPercent() != null) {
                        minFree = Math.min(minFree, Math.max(0.0, 100.0 - r.gpuPercent()));
                        anyMetric = true;
                    }
                    if (r.vramPercent() != null) {
                        minFree = Math.min(minFree, Math.max(0.0, 100.0 - r.vramPercent()));
                        anyMetric = true;
                    }
                }
                if (anyMetric) {
                    headroom = minFree;
                }
            }
            double penalty = assignedTasks * 5.0;
            double affinity = hasModelAffinity(required) ? 15.0 : 0.0;
            return headroom + affinity - penalty;
        }
    }

    @Transactional
    public void register(String node, NodeRegistrationDto input) {
        if (!input.taskSpecVersions().contains("2.2")) throw TaskRules.invalid("taskSpecVersions");
        var now = PlatformTime.nowMicros(clock);
        var instances = nodeMapper.lockNode(node);
        String instance = input.instanceId().toString();
        String caps = docs.encode(input.scenarios());
        var registration = new AlgorithmNodeEntity();
        registration.setNodeId(node);
        registration.setInstanceId(instance);
        registration.setName(input.name());
        registration.setScenarioCodes(caps);
        registration.setLastHeartbeatAt(now);
        boolean instanceChanged = false;
        if (instances.isEmpty()) {
            nodeMapper.insert(registration);
        } else {
            var previous = instances.getFirst();
            if (!previous.getInstanceId().equals(instance)) {
                if ((previous.getLastHeartbeatAt() != null
                                && previous.getLastHeartbeatAt().plusSeconds(45).isAfter(now))
                        || assignmentMapper.liveGrants(node, previous.getInstanceId(), now) > 0) {
                    throw BusinessException.error(ErrorCode.CONFLICT);
                }
                instanceChanged = true;
            }
            nodeMapper.updateById(registration);
        }
        boolean evictWatch = instanceChanged;
        afterCommit(
                () -> {
                    capacityCooldowns.remove(node);
                    if (evictWatch) {
                        evictWatcher(node);
                    }
                });
    }

    @Transactional
    public void offline(String node, UUID instanceId) {
        if (node == null || instanceId == null) {
            return;
        }
        var instances = nodeMapper.lockNode(node);
        if (instances.isEmpty()) {
            return;
        }
        var previous = instances.getFirst();
        if (!instanceId.toString().equals(previous.getInstanceId())) {
            return;
        }
        var update = new AlgorithmNodeEntity();
        update.setNodeId(node);
        update.setLastHeartbeatAt(PlatformTime.nowMicros(clock).minusSeconds(60));
        nodeMapper.updateById(update);
        afterCommit(
                () -> {
                    capacityCooldowns.remove(node);
                    evictWatcher(node);
                });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNodeDeleted(NodeDeletedEvent event) {
        if (event != null && event.nodeId() != null) {
            capacityCooldowns.remove(event.nodeId());
            evictWatcher(event.nodeId());
        }
    }

    private void evictWatcher(String node) {
        var slot = watching.remove(node);
        if (slot != null) {
            slot.cancelTimeout();
            slot.deferred().setResult(watchResponse(slot.traceId(), false, slot.since()));
        }
    }

    public void recordCapacityCooldown(String node) {
        if (node == null || node.isBlank()) {
            return;
        }
        afterCommit(
                () -> {
                    Instant now = clock.instant();
                    capacityCooldowns.entrySet().removeIf(e -> !e.getValue().isAfter(now));
                    capacityCooldowns.put(node, now.plus(CAPACITY_COOLDOWN));
                });
    }

    private boolean inCapacityCooldown(String node) {
        Instant until = capacityCooldowns.get(node);
        if (until == null) return false;
        if (!until.isAfter(clock.instant())) {
            capacityCooldowns.remove(node, until);
            return false;
        }
        return true;
    }

    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
        } else {
            action.run();
        }
    }

    private NodeCapability parseCapability(String reportJson) {
        if (reportJson == null || reportJson.isBlank()) {
            return null;
        }
        try {
            return docs.read(reportJson, NodeCapability.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    List<TaskNodeOptionVo> options() {
        var profileNodes = tokenStore.authorizedProfileNodeIds();
        var since = PlatformTime.nowMicros(clock).minusSeconds(45);
        return nodeMapper.optionRows().stream()
                .filter(
                        n ->
                                settings.getNodeTokens().containsKey(n.nodeId())
                                        || profileNodes.contains(n.nodeId()))
                .map(
                        row -> {
                            boolean online =
                                    row.lastHeartbeatAt() != null
                                            && row.lastHeartbeatAt().isAfter(since);
                            var cap = parseCapability(row.reportJson());
                            boolean fresh =
                                    online
                                            && cap != null
                                            && row.reportedAt() != null
                                            && row.reportedAt().isAfter(since);
                            var res = fresh ? cap.resources() : null;
                            Integer effectiveMax =
                                    combineMaxTasks(row.maxTasks(), fresh ? cap.maxTasks() : null);
                            return new TaskNodeOptionVo(
                                    row.nodeId(),
                                    row.displayName() != null ? row.displayName() : row.name(),
                                    online,
                                    fresh ? cap.runningTasks() : null,
                                    row.assignedTasks(),
                                    effectiveMax,
                                    row.schedulable() != null ? row.schedulable() : "ACTIVE",
                                    fresh && cap.runtimeState() != null
                                            ? cap.runtimeState().name()
                                            : null,
                                    res == null ? null : res.cpuPercent(),
                                    res == null ? null : res.memoryPercent(),
                                    res == null ? null : res.gpuPercent(),
                                    res == null ? null : res.vramPercent(),
                                    fresh && cap.admissionStatus() != null
                                            ? cap.admissionStatus().name()
                                            : null,
                                    fresh
                                                    && cap.runtimeState()
                                                            == NodeCapability.RuntimeState.ONLINE
                                            ? cap.scenarioTracking()
                                            : null);
                        })
                .toList();
    }

    private Member member(CandidateRow row, java.time.LocalDateTime since) {
        var caps = new HashMap<String, String>();
        docs.read(row.scenarioCodes(), JsonNode.class)
                .properties()
                .forEach(e -> caps.put(e.getKey(), e.getValue().asText()));
        var cap = parseCapability(row.reportJson());
        boolean fresh = cap != null && row.reportedAt() != null && row.reportedAt().isAfter(since);
        Integer effectiveMax = combineMaxTasks(row.maxTasks(), fresh ? cap.maxTasks() : null);
        return new Member(
                row.nodeId(),
                row.instanceId(),
                caps,
                row.schedulable() != null ? row.schedulable() : "ACTIVE",
                effectiveMax,
                row.assignedTasks(),
                cap,
                fresh);
    }

    record Requirements(
            Map<String, String> scenarios, boolean credentialedStream, boolean alarmVideo) {}

    private boolean eligible(CandidateRow row, Requirements needed, Set<String> profileNodes) {
        return (settings.getNodeTokens().containsKey(row.nodeId())
                        || profileNodes.contains(row.nodeId()))
                && (!needed.credentialedStream()
                        || settings.allowsCredentialedStream(
                                row.nodeId(), row.allowCredentialedStream()));
    }

    List<Member> selectRanked(
            String target,
            Requirements needed,
            Long excludeTaskId,
            String reuseNodeId,
            boolean respectCooldown) {
        var profileNodes = tokenStore.authorizedProfileNodeIds();
        var since = PlatformTime.nowMicros(clock).minusSeconds(45);
        return nodeMapper.candidateRows(since, target, excludeTaskId).stream()
                .filter(row -> eligible(row, needed, profileNodes))
                .map(row -> member(row, since))
                .filter(
                        node -> {
                            boolean inPlaceReuse =
                                    reuseNodeId != null && reuseNodeId.equals(node.id());
                            boolean cooldownOk =
                                    inPlaceReuse
                                            || !respectCooldown
                                            || !inCapacityCooldown(node.id());
                            return node.supports(needed)
                                    && node.admitsDispatch(inPlaceReuse)
                                    && cooldownOk;
                        })
                .sorted(
                        Comparator.comparing(
                                        (Member m) ->
                                                reuseNodeId != null && reuseNodeId.equals(m.id()))
                                .reversed()
                                .thenComparing(
                                        Comparator.comparingDouble(
                                                        (Member m) ->
                                                                m.dispatchScore(needed.scenarios()))
                                                .reversed())
                                .thenComparingInt(Member::assignedTasks)
                                .thenComparing(Member::id))
                .toList();
    }

    Optional<Member> lockAndVerify(
            String nodeId,
            Requirements needed,
            Long excludeTaskId,
            boolean inPlaceReuse,
            boolean respectCooldown) {
        if (nodeMapper.lockNode(nodeId).isEmpty()) {
            return Optional.empty();
        }
        var profileNodes = tokenStore.authorizedProfileNodeIds();
        var since = PlatformTime.nowMicros(clock).minusSeconds(45);
        return nodeMapper.candidateRows(since, nodeId, excludeTaskId).stream()
                .findFirst()
                .filter(row -> eligible(row, needed, profileNodes))
                .map(row -> member(row, since))
                .filter(
                        node ->
                                node.supports(needed)
                                        && node.admitsDispatch(inPlaceReuse)
                                        && (inPlaceReuse
                                                || !respectCooldown
                                                || !inCapacityCooldown(node.id())));
    }

    long revision(String node, UUID instance) {
        return TaskLookupService.one(nodeMapper.revisions(node, instance.toString()));
    }

    void changed(String node) {
        nodeMapper.advanceRevision(node);
        Long latest = nodeMapper.currentRevision(node);
        afterCommit(() -> wakeWatcher(node, latest));
    }

    private void wakeWatcher(String node, Long latestRevision) {
        var slot = watching.remove(node);
        if (slot == null) return;
        slot.cancelTimeout();
        long current = latestRevision != null ? latestRevision : slot.since() + 1;
        slot.deferred().setResult(watchResponse(slot.traceId(), current != slot.since(), current));
    }

    public DeferredResult<R<NodeWatchVo>> watchAsync(
            String node, UUID instance, long since, int seconds) {
        long current = revision(node, instance);
        String traceId = MDC.get("traceId");
        long timeoutMs = Math.max(0, seconds) * 1000L;
        // Complete idle polls via watchTimer before Servlet AsyncContext times out so normal
        // idle watches do not trigger AsyncListener.onTimeout() error logging.
        var deferred = new DeferredResult<R<NodeWatchVo>>(timeoutMs + WATCH_SERVLET_GRACE_MS);
        if (current != since || seconds <= 0) {
            deferred.setResult(watchResponse(traceId, current != since, current));
            return deferred;
        }
        var slot = new WatchSlot(instance, since, traceId, deferred, new AtomicReference<>());
        if (watching.putIfAbsent(node, slot) != null) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        try {
            deferred.onTimeout(
                    () -> {
                        if (watching.remove(node, slot)) {
                            slot.cancelTimeout();
                            deferred.setResult(watchResponse(traceId, false, since));
                        }
                    });
            deferred.onCompletion(
                    () -> {
                        watching.remove(node, slot);
                        slot.cancelTimeout();
                    });
            // Re-check after registration to avoid missed wakeups between initial read and
            // putIfAbsent.
            long latest = revision(node, instance);
            if (latest != since) {
                if (watching.remove(node, slot)) {
                    slot.cancelTimeout();
                    deferred.setResult(watchResponse(traceId, true, latest));
                }
                return deferred;
            }
            ScheduledFuture<?> future =
                    watchTimer.schedule(
                            () -> {
                                if (watching.remove(node, slot)) {
                                    deferred.setResult(watchResponse(traceId, false, since));
                                }
                            },
                            timeoutMs,
                            TimeUnit.MILLISECONDS);
            slot.timeoutTask().set(future);
            // If woken concurrently right before timeoutTask.set(future), cancel the timer cleanly.
            if (!watching.containsKey(node)) {
                slot.cancelTimeout();
            }
            return deferred;
        } catch (Throwable ex) {
            watching.remove(node, slot);
            slot.cancelTimeout();
            throw ex;
        }
    }
}

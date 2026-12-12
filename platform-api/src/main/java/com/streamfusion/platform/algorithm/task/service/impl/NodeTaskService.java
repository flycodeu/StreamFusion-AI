package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmNodeMapper;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmTaskMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeReceiptDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeReceiptState;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSourceHealthDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSyncDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmTaskEntity;
import com.streamfusion.platform.algorithm.task.pojo.entity.TaskAssignmentEntity;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeInventoryVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.ObservationWindowVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.SourceHealthVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskSpecSnapshotVo;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NodeTaskService {
    private final TaskDocuments docs;
    private final Clock clock;
    private final AlgorithmTaskMapper taskMapper;
    private final TaskAssignmentMapper assignmentMapper;
    private final AlgorithmNodeMapper nodeMapper;

    private final TaskLookupService lookup;
    private final NodeDirectory directory;
    private final TaskSourceConnection sources;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void heartbeat(String node, UUID instance) {
        if (nodeMapper.heartbeat(PlatformTime.nowMicros(clock), node, instance.toString()) != 1)
            throw BusinessException.error(ErrorCode.NOT_FOUND);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<String> sourceHealth(String node, UUID instance, NodeSourceHealthDto request) {
        var now = PlatformTime.nowMicros(clock);
        var accepted = new LinkedHashSet<String>();
        for (var sample : request.items()) {
            var health =
                    new SourceHealthVo(
                            sample.sourceState().name(),
                            sample.reasonCode(),
                            PlatformTime.ofInstant(sample.changedAt()),
                            PlatformTime.ofInstant(sample.lastFrameAt()),
                            PlatformTime.ofInstant(sample.lastObservedAt()),
                            PlatformTime.ofInstant(sample.interruptedAt()),
                            PlatformTime.ofInstant(sample.recoveredAt()),
                            now);
            long id = Long.parseLong(sample.assignmentId());
            if (assignmentMapper.recordSourceHealth(
                                    node, instance.toString(), id, sample, now, docs.encode(health))
                            == 1
                    || assignmentMapper.hasSourceHealth(
                            node, instance.toString(), id, sample, now)) {
                accepted.add(sample.runId().toString());
            }
        }
        return List.copyOf(accepted);
    }

    @Transactional(readOnly = true)
    public NodeInventoryVo inventory(String node, NodeSyncDto sync) {
        long revision = directory.revision(node, sync.instanceId());
        var rows =
                assignmentMapper.inventory(
                        node, sync.instanceId().toString(), sync.afterId(), sync.afterVersion());
        return new NodeInventoryVo(
                "1.1",
                clock.instant(),
                revision,
                rows.stream().limit(100).toList(),
                rows.size() > 100);
    }

    TaskAssignmentEntity owned(String node, UUID instance, long id, long version) {
        return TaskLookupService.one(
                assignmentMapper.owned(node, instance.toString(), id, version));
    }

    private boolean current(AlgorithmTaskEntity t, TaskAssignmentEntity a) {
        return Objects.equals(t.getActiveAssignmentId(), a.id())
                && t.getPublishedVersion() == a.version()
                && "RUNNING".equals(t.getDesiredState());
    }

    private boolean runningPreviousVersion(AlgorithmTaskEntity task, TaskAssignmentEntity a) {
        return "RUNNING".equals(task.getDesiredState())
                && "RUNNING".equals(a.state())
                && Objects.equals(task.getActiveAssignmentId(), a.id())
                && Objects.equals(task.getAppliedVersion(), a.version());
    }

    private void requireActive(AlgorithmTaskEntity task, TaskAssignmentEntity a) {
        if ((!current(task, a) && !runningPreviousVersion(task, a))
                || !Set.of("PENDING_SYNC", "ACCEPTED", "RUNNING").contains(a.state()))
            throw BusinessException.error(ErrorCode.CONFLICT);
    }

    String content(long id, long version) {
        return assignmentMapper.content(id, version);
    }

    @Transactional(readOnly = true)
    public TaskSpecSnapshotVo snapshot(String node, UUID instance, long id, long version) {
        var a = owned(node, instance, id, version);
        requireActive(lookup.task(a.task(), false), a);
        String raw = content(id, version);
        var spec = docs.read(raw, JsonNode.class);
        if (!sources.permitsRecording(spec, a)) throw BusinessException.error(ErrorCode.CONFLICT);
        var from = clock.instant();
        var until = from.plusSeconds(45);
        var activeSince =
                a.lease() != null && PlatformTime.toInstant(a.lease()).isAfter(from)
                        ? PlatformTime.toInstant(a.started() == null ? a.accepted() : a.started())
                        : null;
        return new TaskSpecSnapshotVo(raw, a.sha(), until, windows(spec, from, until, activeSince));
    }

    private List<ObservationWindowVo> windows(
            JsonNode spec, Instant from, Instant until, Instant activeSince) {
        var schedule = docs.json().convertValue(spec.get("schedule"), TaskConfigDto.Schedule.class);
        return ObservationCalendar.grant(
                schedule,
                Instant.parse(spec.path("scheduleAnchor").asText()),
                from,
                until,
                activeSince);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public NodeReceiptVo report(
            String node, UUID instance, long id, long version, NodeReceiptDto report) {
        var task = lookup.task(owned(node, instance, id, version).task(), true);
        var a = owned(node, instance, id, version);
        if (a.epoch() != report.assignmentEpoch() || !a.sha().equals(report.sha256()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        var now = PlatformTime.nowMicros(clock);
        String next = report.state().name();
        String run = report.runId() == null ? null : report.runId().toString();
        if (report.state() == NodeReceiptState.STOPPED) {
            if (!Objects.equals(a.run(), run) || !Set.of("REVOKING", "STOPPED").contains(a.state()))
                throw BusinessException.error(ErrorCode.CONFLICT);
            if (!"STOPPED".equals(a.state())) {
                assignmentMapper.confirmStopped(now, id, version);
                if (!"RUNNING".equals(task.getDesiredState())
                        && assignmentMapper.pendingRevocations(task.getId(), now) == 0)
                    taskMapper.confirmStopped(task.getId());
                directory.changed(node);
            }
            return new NodeReceiptVo(next, null);
        }
        boolean current = current(task, a);
        if (!current && !runningPreviousVersion(task, a))
            throw BusinessException.error(ErrorCode.CONFLICT);
        JsonNode spec = null;
        if (report.state() == NodeReceiptState.ACCEPTED
                || report.state() == NodeReceiptState.RUNNING) {
            spec = docs.read(content(id, version), JsonNode.class);
            boolean denied = !sources.permitsRecording(spec, a);
            var source =
                    denied || a.sourceFingerprint() == null
                            ? null
                            : sources.current(spec.path("camera"));
            if (denied
                    || a.sourceFingerprint() != null
                            && (source == null
                                    || !a.sourceFingerprint().equals(source.fingerprint()))) {
                var reason = denied ? "RECORDING_NOT_AUTHORIZED" : "SOURCE_CONFIGURATION_CHANGED";
                assignmentMapper.revokeSource(id, version, now, reason);
                if (current) taskMapper.waitForNode(task.getId(), reason);
                directory.changed(node);
                return new NodeReceiptVo("REVOKING", null);
            }
        }
        if (report.state() == NodeReceiptState.RUNNING) {
            if (a.lease() == null
                    || !a.lease().isAfter(now)
                    || report.reasonCode() != null
                    || run == null
                    || !Set.of("ACCEPTED", "RUNNING").contains(a.state())
                    || a.run() != null && (!run.equals(a.run()) || !a.lease().isAfter(now)))
                throw BusinessException.error(ErrorCode.CONFLICT);
            if (assignmentMapper.otherLiveGrants(task.getId(), id, now) > 0)
                throw BusinessException.error(ErrorCode.CONFLICT);
            var until = now.plusSeconds(45);
            var observed =
                    report.observedAt() == null
                            ? null
                            : PlatformTime.ofInstant(report.observedAt())
                                    .truncatedTo(ChronoUnit.MICROS);
            var earliest = a.started() == null ? a.accepted() : a.started();
            if (a.run() == null && observed == null) throw TaskRules.invalid("observedAt");
            if (observed != null
                    && (earliest == null
                            || observed.isBefore(earliest)
                            || observed.isAfter(now)
                            || windows(
                                            spec,
                                            report.observedAt(),
                                            report.observedAt().plusNanos(1),
                                            null)
                                    .isEmpty())) throw TaskRules.invalid("observedAt");
            if (a.run() == null) {
                assignmentMapper.retireOlderVersions(now, task.getId(), id, version);
                taskMapper.markApplied(version, task.getId());
                directory.changed(node);
            }
            if (assignmentMapper.markRunning(
                            run, observed == null ? now : observed, until, id, version)
                    != 1) throw BusinessException.error(ErrorCode.CONFLICT);
            if (observed != null) taskMapper.recordObservation(observed, task.getId());
            return new NodeReceiptVo(next, PlatformTime.toInstant(until));
        }
        if (report.state() == NodeReceiptState.ACCEPTED
                && Set.of("PENDING_SYNC", "ACCEPTED").contains(a.state())) {
            if (run != null || report.reasonCode() != null || report.observedAt() != null)
                throw TaskRules.invalid("state");
            if (assignmentMapper.otherLiveGrants(task.getId(), id, now) > 0)
                throw BusinessException.error(ErrorCode.CONFLICT);
            var until = now.plusSeconds(45);
            if (assignmentMapper.markAccepted(now, until, id, version) != 1)
                throw BusinessException.error(ErrorCode.CONFLICT);
            taskMapper.markStarting(task.getId());
            return new NodeReceiptVo(next, PlatformTime.toInstant(until));
        }
        if (report.observedAt() != null || !Objects.equals(a.run(), run))
            throw TaskRules.invalid("runId");
        boolean error = report.state() != NodeReceiptState.ACCEPTED;
        if (error != (report.reasonCode() != null)) throw TaskRules.invalid("reasonCode");
        if (next.equals(a.state()) && Objects.equals(a.reason(), report.reasonCode()))
            return new NodeReceiptVo(next, null);
        if (report.state() == NodeReceiptState.FAILED
                ? !Set.of("ACCEPTED", "RUNNING").contains(a.state())
                : !"PENDING_SYNC".equals(a.state()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        assignmentMapper.recordDecision(
                next,
                report.reasonCode(),
                report.state() == NodeReceiptState.FAILED ? now : null,
                id,
                version);
        if (Set.of("CAPACITY_EXCEEDED", "INSUFFICIENT_VRAM", "DECODER_EXHAUSTED")
                .contains(report.reasonCode())) {
            directory.recordCapacityCooldown(node);
        }
        if (current)
            taskMapper.recordDecision(error ? next : "STARTING", report.reasonCode(), task.getId());
        return new NodeReceiptVo(next, null);
    }
}

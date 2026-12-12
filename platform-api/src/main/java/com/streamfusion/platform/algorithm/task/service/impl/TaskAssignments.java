package com.streamfusion.platform.algorithm.task.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmTaskMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskVersionMapper;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmTaskEntity;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskNodeOptionVo;
import com.streamfusion.platform.camera.device.service.CameraRecordingRevoked;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class TaskAssignments {
    private final TaskDocuments docs;
    private final Clock clock;
    private final TaskVersionMapper versionMapper;
    private final AlgorithmTaskMapper taskMapper;
    private final TaskAssignmentMapper assignmentMapper;

    private final TaskLookupService lookup;
    private final TaskPublication publication;
    private final NodeDirectory directory;
    private final TaskSourceConnection sources;

    List<TaskNodeOptionVo> options() {
        return directory.options();
    }

    void dispatch(AlgorithmTaskEntity task, long version, ObjectNode config, boolean restart) {
        dispatch(task, version, config, restart, false);
    }

    private void dispatch(
            AlgorithmTaskEntity task,
            long version,
            ObjectNode config,
            boolean restart,
            boolean reconcile) {
        if (taskMapper.disabledScenes(task.getId(), version) > 0) {
            revoke(task.getId());
            taskMapper.waitForNode(task.getId(), "SCENARIO_DISABLED");
            return;
        }
        if (!sources.lockRecordingIfNeeded(config)) {
            revoke(task.getId());
            taskMapper.waitForNode(task.getId(), "RECORDING_NOT_AUTHORIZED");
            return;
        }
        var source = sources.current(config.path("camera"));
        if (source == null) {
            revoke(task.getId());
            taskMapper.waitForNode(task.getId(), "SOURCE_UNAVAILABLE");
            return;
        }
        String target = config.path("targetNodeId").asText(null);
        boolean respectCooldown = reconcile || target == null;
        var previous = assignmentMapper.latest(task.getId());
        String reuseNodeId =
                !restart
                                && task.getActiveAssignmentId() != null
                                && previous != null
                                && task.getActiveAssignmentId() == previous.id()
                                && "RUNNING".equals(task.getDesiredState())
                                && (target == null || target.equals(previous.nodeId()))
                        ? previous.nodeId()
                        : null;

        var expanded =
                restart ? publication.compatibleSnapshot(config, task.getId(), version) : config;
        var selected =
                selectLockedCandidate(
                        target,
                        requirements(expanded, source),
                        task.getId(),
                        reuseNodeId,
                        previous,
                        respectCooldown);
        if (selected.isEmpty() && !expanded.equals(config)) {
            expanded = config;
            selected =
                    selectLockedCandidate(
                            target,
                            requirements(config, source),
                            task.getId(),
                            reuseNodeId,
                            previous,
                            respectCooldown);
        }
        if (selected.isEmpty()) {
            revoke(task.getId());
            taskMapper.waitForNode(task.getId(), "NO_COMPATIBLE_NODE");
            return;
        }
        var node = selected.get();
        boolean reuse =
                reuseNodeId != null
                        && previous != null
                        && node.id().equals(previous.nodeId())
                        && node.instance().equals(previous.instanceId());
        long epoch = previous == null ? 1 : previous.epoch() + (reuse ? 0 : 1);
        long id = reuse ? task.getActiveAssignmentId() : IdWorker.getId();
        if (!reuse) revoke(task.getId());
        else assignmentMapper.revokePendingVersions(id);
        String spec = docs.encode(publication.spec(expanded, task.getId(), version, id, epoch));
        assignmentMapper.createAllocation(
                id,
                task.getId(),
                version,
                epoch,
                node.id(),
                node.instance(),
                spec,
                TaskDocuments.digest(spec));
        taskMapper.assign(id, task.getId());
        directory.changed(node.id());
    }

    private Optional<NodeDirectory.Member> selectLockedCandidate(
            String target,
            NodeDirectory.Requirements needed,
            long taskId,
            String reuseNodeId,
            TaskAssignmentMapper.LatestAssignment previous,
            boolean respectCooldown) {
        for (var candidate :
                directory.selectRanked(target, needed, taskId, reuseNodeId, respectCooldown)) {
            boolean inPlaceReuse =
                    reuseNodeId != null
                            && previous != null
                            && candidate.id().equals(previous.nodeId())
                            && candidate.instance().equals(previous.instanceId());
            var verified =
                    directory.lockAndVerify(
                            candidate.id(), needed, taskId, inPlaceReuse, respectCooldown);
            if (verified.isPresent()) {
                return verified;
            }
        }
        return Optional.empty();
    }

    private static NodeDirectory.Requirements requirements(
            ObjectNode config, TaskSourceConnection.Source source) {
        var required = new HashMap<String, String>();
        for (var scene : config.withArray("scenarios"))
            required.put(
                    scene.path("scenarioCode").asText(), scene.path("parameterRevision").asText());
        return new NodeDirectory.Requirements(
                required,
                source.forwardsCredentials(),
                TaskSourceConnection.requestsRecording(config));
    }

    // Called in the channel write transaction. Do not take task or node locks here.
    @EventListener
    public void revokeRecording(CameraRecordingRevoked event) {
        long id = 0, version = 0;
        while (true) {
            var rows =
                    assignmentMapper.recordingCandidates(event.cameraId(), event.at(), id, version);
            if (rows.isEmpty()) return;
            for (var row : rows) {
                if (TaskSourceConnection.requestsRecording(docs.read(row.spec(), JsonNode.class)))
                    assignmentMapper.revokeRecording(row.id(), row.version(), event.at());
            }
            id = rows.getLast().id();
            version = rows.getLast().version();
        }
    }

    void revoke(long task) {
        var nodes = assignmentMapper.affectedNodes(task);
        assignmentMapper.revoke(task);
        nodes.forEach(directory::changed);
    }

    // Process a bounded page per heartbeat. The cursor also advances past ineligible tasks.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long reconcile(long cursor) {
        var tasks =
                assignmentMapper.tasksToReconcile(
                        cursor,
                        PlatformTime.nowMicros(clock).minusMinutes(5),
                        PlatformTime.nowMicros(clock));
        for (long id : tasks) {
            var task = lookup.task(id, true);
            if (!"RUNNING".equals(task.getDesiredState())) continue;
            if (task.getActiveAssignmentId() != null
                    && assignmentMapper.activeAllocation(
                                    task.getActiveAssignmentId(),
                                    task.getPublishedVersion(),
                                    PlatformTime.nowMicros(clock).minusMinutes(5),
                                    PlatformTime.nowMicros(clock))
                            > 0) continue;
            var snapshot = versionMapper.configuration(id, task.getPublishedVersion());
            dispatch(
                    task,
                    task.getPublishedVersion(),
                    docs.readSnapshotObject(snapshot),
                    true,
                    true);
        }
        return tasks.size() < 32 ? 0 : tasks.getLast();
    }
}

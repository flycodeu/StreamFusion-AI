package com.streamfusion.platform.algorithm.task.mapper;

import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSourceHealthDto;
import com.streamfusion.platform.algorithm.task.pojo.entity.TaskAssignmentEntity;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeAssignmentVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskRunVo;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TaskAssignmentMapper {
    record PreviewRun(String nodeId, String runId, String spec) {}

    PreviewRun previewRun(@Param("taskId") long taskId, @Param("now") LocalDateTime now);

    record LatestAssignment(long id, long epoch, String nodeId, String instanceId) {}

    record EventAuthority(
            LocalDateTime started, LocalDateTime stopped, LocalDateTime leaseUntil, String spec) {}

    LatestAssignment latest(@Param("taskId") long taskId);

    List<EventAuthority> eventAuthority(
            @Param("taskId") long taskId,
            @Param("id") String id,
            @Param("version") long version,
            @Param("run") String run);

    List<TaskRunVo> history(@Param("taskId") long taskId, @Param("now") LocalDateTime now);

    long liveGrants(
            @Param("node") String node,
            @Param("instance") String instance,
            @Param("now") LocalDateTime now);

    List<NodeAssignmentVo> inventory(
            @Param("node") String node,
            @Param("instance") String instance,
            @Param("afterId") long afterId,
            @Param("afterVersion") long afterVersion);

    List<TaskAssignmentEntity> owned(
            @Param("node") String node,
            @Param("instance") String instance,
            @Param("id") long id,
            @Param("version") long version);

    String content(@Param("id") long id, @Param("version") long version);

    record RecordingCandidate(long id, long version, String spec) {}

    List<RecordingCandidate> recordingCandidates(
            long cameraId, LocalDateTime at, long afterId, long afterVersion);

    int revokeRecording(long id, long version, LocalDateTime at);

    int recordSourceHealth(
            @Param("node") String node,
            @Param("instance") String instance,
            @Param("id") long id,
            @Param("sample") NodeSourceHealthDto.Sample sample,
            @Param("now") LocalDateTime now,
            @Param("healthJson") String healthJson);

    boolean hasSourceHealth(
            @Param("node") String node,
            @Param("instance") String instance,
            @Param("id") long id,
            @Param("sample") NodeSourceHealthDto.Sample sample,
            @Param("now") LocalDateTime now);

    int bindSource(
            @Param("id") long id,
            @Param("version") long version,
            @Param("fingerprint") String fingerprint,
            @Param("now") LocalDateTime now);

    int revokeSource(
            @Param("id") long id,
            @Param("version") long version,
            @Param("now") LocalDateTime now,
            @Param("reason") String reason);

    int confirmStopped(
            @Param("now") LocalDateTime now, @Param("id") long id, @Param("version") long version);

    long pendingRevocations(@Param("taskId") long taskId, @Param("now") LocalDateTime now);

    long blockingAssignments(@Param("node") String node, @Param("now") LocalDateTime now);

    int retireOlderVersions(
            @Param("now") LocalDateTime now,
            @Param("taskId") long taskId,
            @Param("id") long id,
            @Param("version") long version);

    int markRunning(
            @Param("run") String run,
            @Param("now") LocalDateTime now,
            @Param("until") LocalDateTime until,
            @Param("id") long id,
            @Param("version") long version);

    long otherLiveGrants(
            @Param("taskId") long taskId, @Param("id") long id, @Param("now") LocalDateTime now);

    int markAccepted(
            @Param("now") LocalDateTime now,
            @Param("until") LocalDateTime until,
            @Param("id") long id,
            @Param("version") long version);

    int recordDecision(
            @Param("state") String state,
            @Param("reason") String reason,
            @Param("stopped") LocalDateTime stopped,
            @Param("id") long id,
            @Param("version") long version);

    int revokePendingVersions(@Param("id") long id);

    int createAllocation(
            @Param("id") long id,
            @Param("taskId") long taskId,
            @Param("version") long version,
            @Param("epoch") long epoch,
            @Param("node") String node,
            @Param("instance") String instance,
            @Param("spec") String spec,
            @Param("digest") String digest);

    List<String> affectedNodes(@Param("taskId") long taskId);

    int revoke(@Param("taskId") long taskId);

    List<Long> tasksToReconcile(
            @Param("cursor") long cursor,
            @Param("stale") LocalDateTime stale,
            @Param("now") LocalDateTime now);

    long activeAllocation(
            @Param("id") long id,
            @Param("version") long version,
            @Param("stale") LocalDateTime stale,
            @Param("now") LocalDateTime now);
}

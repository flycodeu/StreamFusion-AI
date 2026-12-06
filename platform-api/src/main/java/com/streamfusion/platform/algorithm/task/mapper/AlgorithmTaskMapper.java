package com.streamfusion.platform.algorithm.task.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmTaskEntity;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AlgorithmTaskMapper extends BaseMapper<AlgorithmTaskEntity> {

    int incrementVersion(
            @Param("actor") long actor,
            @Param("now") LocalDateTime now,
            @Param("taskId") long taskId);

    long disabledScenes(@Param("taskId") long taskId, @Param("version") long version);

    int recordCurrentObservation(
            @Param("observed") LocalDateTime observed,
            @Param("taskId") long taskId,
            @Param("assignmentId") String assignmentId,
            @Param("version") long version);

    int deleteReferences(@Param("taskId") long taskId, @Param("version") long version);

    int insertReferences(
            @Param("taskId") long taskId,
            @Param("version") long version,
            @Param("bindings") List<TaskConfigDto.Binding> bindings);

    int recordObservation(@Param("at") LocalDateTime at, @Param("taskId") long taskId);

    default int markStarted(long taskId) {
        return update(byTaskId(taskId).set(AlgorithmTaskEntity::getDesiredState, "RUNNING"));
    }

    default int markPublished(long version, long taskId) {
        return update(
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getDesiredState, "RUNNING")
                        .set(AlgorithmTaskEntity::getPublishedVersion, version));
    }

    default int markStopped(String desired, String actual, long taskId) {
        var wrapper =
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getDesiredState, desired)
                        .set(AlgorithmTaskEntity::getActualState, actual)
                        .set(AlgorithmTaskEntity::getReason, null);
        if ("STOPPED".equals(actual)) {
            wrapper.set(AlgorithmTaskEntity::getActiveAssignmentId, null);
        }
        return update(wrapper);
    }

    default int discardDraft(long taskId) {
        return update(
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getDraftJson, null)
                        .set(AlgorithmTaskEntity::getStreamProfileId, null));
    }

    default int confirmStopped(long taskId) {
        return update(
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getActualState, "STOPPED")
                        .set(AlgorithmTaskEntity::getActiveAssignmentId, null)
                        .set(AlgorithmTaskEntity::getAppliedVersion, null)
                        .set(AlgorithmTaskEntity::getReason, null));
    }

    default int markApplied(long version, long taskId) {
        return update(
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getActualState, "RUNNING")
                        .set(AlgorithmTaskEntity::getAppliedVersion, version)
                        .set(AlgorithmTaskEntity::getObservedAt, null)
                        .set(AlgorithmTaskEntity::getReason, null));
    }

    default int markStarting(long taskId) {
        return update(
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getActualState, "STARTING")
                        .set(AlgorithmTaskEntity::getReason, null));
    }

    default int recordDecision(String state, String reason, long taskId) {
        return update(
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getActualState, state)
                        .set(AlgorithmTaskEntity::getReason, reason));
    }

    default int waitForNode(long taskId, String reason) {
        return update(
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getActiveAssignmentId, null)
                        .set(AlgorithmTaskEntity::getActualState, "WAITING_NODE")
                        .set(AlgorithmTaskEntity::getReason, reason));
    }

    default int assign(long assignmentId, long taskId) {
        return update(
                byTaskId(taskId)
                        .set(AlgorithmTaskEntity::getActiveAssignmentId, assignmentId)
                        .set(AlgorithmTaskEntity::getActualState, "PENDING_SYNC")
                        .set(AlgorithmTaskEntity::getReason, null));
    }

    private LambdaUpdateWrapper<AlgorithmTaskEntity> byTaskId(long taskId) {
        return Wrappers.<AlgorithmTaskEntity>lambdaUpdate().eq(AlgorithmTaskEntity::getId, taskId);
    }
}

package com.streamfusion.platform.algorithm.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmNodeEntity;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AlgorithmNodeMapper extends BaseMapper<AlgorithmNodeEntity> {

    record CandidateRow(
            String nodeId,
            String instanceId,
            String name,
            String displayName,
            String scenarioCodes,
            LocalDateTime lastHeartbeatAt,
            long assignmentRevision,
            Integer maxTasks,
            String schedulable,
            Boolean allowCredentialedStream,
            String reportJson,
            LocalDateTime reportedAt,
            int assignedTasks) {}

    List<AlgorithmNodeEntity> lockNode(@Param("node") String node);

    List<CandidateRow> candidateRows(
            @Param("since") LocalDateTime since,
            @Param("target") String target,
            @Param("excludeTaskId") Long excludeTaskId);

    List<CandidateRow> optionRows();

    List<Long> revisions(@Param("node") String node, @Param("instance") String instance);

    Long currentRevision(@Param("node") String node);

    int advanceRevision(@Param("node") String node);

    int heartbeat(
            @Param("now") LocalDateTime now,
            @Param("node") String node,
            @Param("instance") String instance);
}

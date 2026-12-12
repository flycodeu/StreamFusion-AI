package com.streamfusion.platform.algorithm.task.mapper;

import com.streamfusion.platform.algorithm.task.pojo.dto.TaskQueryDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskResultVo;
import com.streamfusion.platform.camera.scope.CameraAccessService.Visibility;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TaskListMapper {

    record TaskSummaryRow(
            String id,
            String name,
            String cameraId,
            String cameraName,
            String version,
            String publishedVersion,
            String appliedVersion,
            String desiredState,
            String actualState,
            String reason,
            LocalDateTime observedAt,
            String displayJson,
            String sourceHealthJson) {}

    record ScenarioBindingRow(String taskId, String bindingId, String scenarioName) {}

    record GroupCount(Long groupId, long taskCount, long runningCount) {}

    record TaskCount(long taskCount, long runningCount) {}

    record CameraOption(
            String id, String name, String parentId, long taskCount, long runningCount) {}

    TaskSummaryRow summary(@Param("taskId") long taskId, @Param("now") LocalDateTime now);

    List<TaskSummaryRow> list(
            @Param("visibility") Visibility visibility,
            @Param("f") TaskQueryDto f,
            @Param("groups") List<Long> groups,
            @Param("now") LocalDateTime now,
            @Param("size") int size,
            @Param("offset") long offset);

    List<ScenarioBindingRow> scenarioBindings(@Param("taskIds") List<Long> taskIds);

    TaskCount count(
            @Param("visibility") Visibility visibility,
            @Param("f") TaskQueryDto f,
            @Param("groups") List<Long> groups,
            @Param("now") LocalDateTime now);

    List<GroupCount> groupCounts(
            @Param("visibility") Visibility visibility, @Param("now") LocalDateTime now);

    List<CameraOption> cameraOptions(
            @Param("visibility") Visibility visibility,
            @Param("now") LocalDateTime now,
            @Param("parentId") Long parentId,
            @Param("pattern") String pattern,
            @Param("size") int size,
            @Param("offset") long offset);

    long cameraCount(
            @Param("visibility") Visibility visibility,
            @Param("parentId") Long parentId,
            @Param("pattern") String pattern);

    List<TaskResultVo> results(
            @Param("visibility") Visibility visibility,
            @Param("taskId") Long taskId,
            @Param("evidenceTimeoutCutoff") LocalDateTime evidenceTimeoutCutoff,
            @Param("size") int size,
            @Param("offset") long offset);

    long resultCount(@Param("visibility") Visibility visibility, @Param("taskId") Long taskId);
}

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
            String displayJson) {}

    record ScenarioBindingRow(String taskId, String bindingId, String scenarioName) {}

    TaskSummaryRow summary(@Param("taskId") long taskId, @Param("now") LocalDateTime now);

    List<TaskSummaryRow> list(
            @Param("visibility") Visibility visibility,
            @Param("f") TaskQueryDto f,
            @Param("now") LocalDateTime now,
            @Param("size") int size,
            @Param("offset") long offset);

    List<ScenarioBindingRow> scenarioBindings(@Param("taskIds") List<Long> taskIds);

    long count(
            @Param("visibility") Visibility visibility,
            @Param("f") TaskQueryDto f,
            @Param("now") LocalDateTime now);

    List<TaskResultVo> results(
            @Param("visibility") Visibility visibility,
            @Param("taskId") Long taskId,
            @Param("size") int size,
            @Param("offset") long offset);

    long resultCount(@Param("visibility") Visibility visibility, @Param("taskId") Long taskId);
}

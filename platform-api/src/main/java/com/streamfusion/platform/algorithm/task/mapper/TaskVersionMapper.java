package com.streamfusion.platform.algorithm.task.mapper;

import com.streamfusion.platform.algorithm.task.pojo.entity.TaskVersionEntity;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TaskVersionMapper {
    List<TaskVersionEntity> versions(@Param("taskId") long taskId);

    String configuration(@Param("taskId") long taskId, @Param("version") long version);

    int publishVersion(TaskVersionEntity record);

    long cameraReferences(
            @Param("cameraIds") List<Long> cameraIds,
            @Param("profileId") Long profileId,
            @Param("now") LocalDateTime now);
}

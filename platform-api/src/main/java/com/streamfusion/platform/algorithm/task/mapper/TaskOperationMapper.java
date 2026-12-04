package com.streamfusion.platform.algorithm.task.mapper;

import com.streamfusion.platform.algorithm.task.pojo.entity.TaskOperationEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TaskOperationMapper {
    TaskOperationEntity operation(@Param("actor") long actor, @Param("operation") String operation);

    int saveOperation(TaskOperationEntity record);
}

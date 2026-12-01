package com.streamfusion.platform.storage.tasks.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.storage.tasks.entity.StorageTask;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface StorageTaskMapper extends BaseMapper<StorageTask> {}

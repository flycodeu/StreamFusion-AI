package com.streamfusion.platform.storage.configuration.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.storage.configuration.entity.StorageInstance;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface StorageInstanceMapper extends BaseMapper<StorageInstance> {}

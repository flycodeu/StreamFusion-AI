package com.streamfusion.platform.storage.maintenance.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.storage.maintenance.entity.StorageCleanupItem;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface StorageCleanupItemMapper extends BaseMapper<StorageCleanupItem> {}

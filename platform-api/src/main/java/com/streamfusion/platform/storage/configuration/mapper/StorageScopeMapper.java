package com.streamfusion.platform.storage.configuration.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.storage.configuration.entity.StorageScope;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface StorageScopeMapper extends BaseMapper<StorageScope> {}

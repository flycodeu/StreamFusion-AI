package com.streamfusion.platform.algorithm.catalog.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.streamfusion.platform.algorithm.catalog.pojo.entity.ScenarioCategoryEntity;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.CategoryOptionVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioCategoryVo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ScenarioCategoryMapper extends BaseMapper<ScenarioCategoryEntity> {
    ScenarioCategoryVo find(@Param("id") long id);

    Long lockId(@Param("id") long id);

    String lockCode(@Param("code") String code);

    IPage<ScenarioCategoryVo> list(Page<ScenarioCategoryVo> page, @Param("pattern") String pattern);

    IPage<CategoryOptionVo> options(Page<CategoryOptionVo> page, @Param("pattern") String pattern);
}

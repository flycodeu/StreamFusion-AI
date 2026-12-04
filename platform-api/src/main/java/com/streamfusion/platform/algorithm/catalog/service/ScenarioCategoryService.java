package com.streamfusion.platform.algorithm.catalog.service;

import com.streamfusion.platform.algorithm.catalog.pojo.dto.CatalogPageQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CategoryCreateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CategoryUpdateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioCategoryVo;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;

public interface ScenarioCategoryService {
    PageResultVo<ScenarioCategoryVo> list(CatalogPageQueryDto filter);

    ScenarioCategoryVo get(String id);

    ScenarioCategoryVo create(CategoryCreateDto input, AuditContextDto context);

    ScenarioCategoryVo rename(String idValue, CategoryUpdateDto input, AuditContextDto context);

    void delete(String idValue, String version, AuditContextDto context);
}

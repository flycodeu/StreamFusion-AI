package com.streamfusion.platform.algorithm.catalog.service;

import com.streamfusion.platform.algorithm.catalog.pojo.dto.CatalogPageQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioCreateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioUpdateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.CategoryOptionVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioUsageVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioVo;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;

public interface ScenarioCatalogService {
    PageResultVo<ScenarioVo> list(ScenarioQueryDto filter);

    PageResultVo<CategoryOptionVo> categoryOptions(CatalogPageQueryDto filter);

    ScenarioUsageVo usage(String id, CatalogPageQueryDto page);

    ScenarioVo get(String id);

    ScenarioVo create(ScenarioCreateDto input, AuditContextDto context);

    ScenarioVo update(String idValue, ScenarioUpdateDto input, AuditContextDto context);

    ScenarioVo enable(String idValue, String version, boolean enabled, AuditContextDto context);

    void delete(String idValue, String expected, AuditContextDto context);
}

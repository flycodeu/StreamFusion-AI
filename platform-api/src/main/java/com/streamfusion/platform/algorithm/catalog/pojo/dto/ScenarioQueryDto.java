package com.streamfusion.platform.algorithm.catalog.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Schema(description = "场景分页查询")
public class ScenarioQueryDto extends CatalogPageQueryDto {
    @Schema(description = "分类编码")
    private String category;

    @Schema(description = "启用状态")
    private Boolean enabled;
}

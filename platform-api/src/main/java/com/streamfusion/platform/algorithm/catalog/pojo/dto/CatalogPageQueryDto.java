package com.streamfusion.platform.algorithm.catalog.pojo.dto;

import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Schema(description = "场景目录关键词与分页")
public class CatalogPageQueryDto extends PageQueryDto {
    @Schema(description = "名称或编码关键词")
    private String keyword;
}

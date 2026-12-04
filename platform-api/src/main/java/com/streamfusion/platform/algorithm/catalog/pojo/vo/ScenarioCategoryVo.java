package com.streamfusion.platform.algorithm.catalog.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;

public record ScenarioCategoryVo(
        @Schema(description = "分类 ID") String id,
        @Schema(description = "场景分类编码") String code,
        @Schema(description = "场景分类名称") String name,
        @Schema(description = "编辑版本号，用于并发校验") String version,
        @Schema(description = "引用此分类的场景数") long usageCount) {}

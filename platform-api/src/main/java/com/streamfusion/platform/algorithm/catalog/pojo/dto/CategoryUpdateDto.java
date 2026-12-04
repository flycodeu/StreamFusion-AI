package com.streamfusion.platform.algorithm.catalog.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record CategoryUpdateDto(
        @Schema(description = "场景分类名称") String name,
        @Schema(description = "编辑版本号，用于并发校验") String version) {}

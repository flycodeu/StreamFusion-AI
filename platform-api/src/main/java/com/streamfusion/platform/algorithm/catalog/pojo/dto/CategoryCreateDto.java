package com.streamfusion.platform.algorithm.catalog.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record CategoryCreateDto(
        @Schema(description = "场景分类编码") String code, @Schema(description = "场景分类名称") String name) {}

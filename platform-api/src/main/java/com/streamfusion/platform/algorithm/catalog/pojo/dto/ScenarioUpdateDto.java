package com.streamfusion.platform.algorithm.catalog.pojo.dto;

import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;

public record ScenarioUpdateDto(
        @Schema(description = "场景名称") String name,
        @Schema(description = "所属分类编码") String category,
        @Schema(description = "编辑版本号，用于并发校验") String version,
        @Schema(description = "场景布控默认值；省略时保留现有值") @Valid ScenarioParameters defaults) {}

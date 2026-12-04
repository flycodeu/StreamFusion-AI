package com.streamfusion.platform.algorithm.catalog.pojo.dto;

import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;

public record ScenarioCreateDto(
        @Schema(description = "场景名称") String name,
        @Schema(description = "稳定的场景编码") String scenarioCode,
        @Schema(description = "所属分类编码") String category,
        @Schema(description = "勾选的参数及默认值；省略时沿用已有预设") @Valid ScenarioParameters defaults) {}

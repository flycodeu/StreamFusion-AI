package com.streamfusion.platform.algorithm.task.pojo.vo;

import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters;
import io.swagger.v3.oas.annotations.media.Schema;

public record TaskScenarioOptionVo(
        @Schema(description = "场景目录 ID") String id,
        @Schema(description = "稳定的场景编码") String scenarioCode,
        @Schema(description = "场景名称") String name,
        @Schema(description = "是否已启用") boolean enabled,
        @Schema(description = "适用的场景参数约定修订号") String parameterRevision,
        @Schema(description = "场景当前有效的布控默认值") ScenarioParameters defaults) {}

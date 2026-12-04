package com.streamfusion.platform.algorithm.catalog.pojo.vo;

import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters;
import io.swagger.v3.oas.annotations.media.Schema;

public record ScenarioContractVo(
        @Schema(description = "场景参数约定修订号") String parameterRevision,
        @Schema(description = "场景当前有效的布控默认值") ScenarioParameters defaults) {}

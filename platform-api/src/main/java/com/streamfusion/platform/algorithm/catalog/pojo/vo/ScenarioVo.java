package com.streamfusion.platform.algorithm.catalog.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

public record ScenarioVo(
        @Schema(description = "场景目录 ID") String id,
        @Schema(description = "稳定的场景编码") String scenarioCode,
        @Schema(description = "场景名称") String name,
        @Schema(description = "所属分类编码") String category,
        @Schema(description = "分类名称") String categoryName,
        @Schema(description = "是否已启用") boolean enabled,
        @Schema(description = "编辑版本号，用于并发校验") String version,
        @Schema(description = "创建账号 ID") String createdBy,
        @Schema(description = "最后修改账号 ID") String updatedBy,
        @Schema(description = "创建时间") Instant createdAt,
        @Schema(description = "最后修改时间") Instant updatedAt,
        @Schema(description = "参数对接状态与有效默认值") ScenarioContractVo contract) {}

package com.streamfusion.platform.algorithm.task.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.UUID;

public record NodeSyncDto(
        @Schema(description = "节点本次启动生成的实例 UUID") @NotNull UUID instanceId,
        @Schema(description = "清单分页游标中的上一条分配 ID，首页为 0") @PositiveOrZero long afterId,
        @Schema(description = "清单分页游标中的上一条任务版本号，首页为 0") @PositiveOrZero long afterVersion) {}

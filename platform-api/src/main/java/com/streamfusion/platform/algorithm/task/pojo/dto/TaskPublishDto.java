package com.streamfusion.platform.algorithm.task.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;

public record TaskPublishDto(
        @Schema(description = "任务草稿编辑版本") String version,
        @Schema(description = "页面预检的有效配置摘要；旧客户端可省略") @Pattern(regexp = "[0-9a-f]{64}")
                String configurationDigest) {}

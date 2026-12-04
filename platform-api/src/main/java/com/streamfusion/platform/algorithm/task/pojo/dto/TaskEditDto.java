package com.streamfusion.platform.algorithm.task.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

public record TaskEditDto(
        @Schema(description = "编辑版本号，用于并发校验") String version,
        @Schema(description = "可编辑的任务草稿") @NotNull @Valid TaskConfigDto draft) {}

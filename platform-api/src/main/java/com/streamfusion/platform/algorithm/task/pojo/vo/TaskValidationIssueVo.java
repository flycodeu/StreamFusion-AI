package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;

public record TaskValidationIssueVo(
        @Schema(description = "存在问题的配置字段路径") String path,
        @Schema(description = "具体问题及修改提示") String message) {}

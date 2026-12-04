package com.streamfusion.platform.algorithm.task.pojo.vo;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record TaskValidationVo(
        @Schema(description = "发布预检发现的问题列表") List<TaskValidationIssueVo> issues,
        @Schema(description = "展开继承与默认值后的有效配置") JsonNode effective,
        @Schema(description = "本次预检的配置摘要") String configurationDigest,
        @Schema(description = "相对上一发布版本变化的继承参数") List<String> inheritedChanges) {}

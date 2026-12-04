package com.streamfusion.platform.algorithm.task.pojo.vo;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

public record TaskPublishedVersionVo(
        @Schema(description = "发布时冻结的任务版本号") String taskVersion,
        @Schema(description = "该版本的发布时间") LocalDateTime publishedAt,
        @Schema(description = "发布时冻结的有效配置") JsonNode configuration) {}

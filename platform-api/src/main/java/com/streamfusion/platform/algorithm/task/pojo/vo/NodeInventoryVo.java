package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public record NodeInventoryVo(
        @Schema(description = "协议版本号") String schemaVersion,
        @Schema(description = "平台生成本次响应的时间") Instant serverTime,
        @Schema(description = "节点分配清单的修订号") long assignmentRevision,
        @Schema(description = "当前页的分配清单") List<NodeAssignmentVo> assignments,
        @Schema(description = "是否还有下一页分配") boolean hasMore) {}

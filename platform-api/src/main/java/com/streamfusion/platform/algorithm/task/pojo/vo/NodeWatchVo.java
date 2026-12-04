package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;

public record NodeWatchVo(
        @Schema(description = "等待期间分配清单是否发生变化") boolean changed,
        @Schema(description = "节点分配清单的修订号") long assignmentRevision) {}

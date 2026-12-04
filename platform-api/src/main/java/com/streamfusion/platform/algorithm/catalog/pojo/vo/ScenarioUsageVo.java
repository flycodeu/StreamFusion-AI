package com.streamfusion.platform.algorithm.catalog.pojo.vo;

import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import io.swagger.v3.oas.annotations.media.Schema;

public record ScenarioUsageVo(
        @Schema(description = "是否有当前任务引用该场景，包含当前用户不可见的任务") boolean occupied,
        @Schema(description = "是否有已发布的任务版本引用该场景") boolean historical,
        @Schema(description = "当前用户有权查看的占用任务，按页返回") PageResultVo<Task> tasks) {
    public record Task(
            @Schema(description = "任务 ID") String id,
            @Schema(description = "任务名称") String name,
            @Schema(description = "任务期望状态") String desiredState) {}
}

package com.streamfusion.platform.algorithm.task.pojo.vo;

import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record TaskDetailVo(
        @Schema(description = "任务当前状态与版本摘要") TaskSummaryVo task,
        @Schema(description = "可编辑的任务草稿") TaskConfigDto draft,
        @Schema(description = "草稿所引用的场景选项") List<TaskScenarioOptionVo> scenes) {}

package com.streamfusion.platform.algorithm.task.pojo.vo;

import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Getter;

@Getter
public class TaskPageVo extends PageResultVo<TaskSummaryVo> {
    @Schema(description = "当前筛选条件下实际状态为运行中的任务数，包含各页")
    private final long runningCount;

    public TaskPageVo(
            List<TaskSummaryVo> items, int page, int size, long total, long runningCount) {
        super(items, page, size, total);
        this.runningCount = runningCount;
    }
}

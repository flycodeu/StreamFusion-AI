package com.streamfusion.platform.algorithm.task.pojo.vo;

import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import java.util.List;
import lombok.Getter;

@Getter
public class TaskPageVo extends PageResultVo<TaskSummaryVo> {
    private final long runningCount;

    public TaskPageVo(
            List<TaskSummaryVo> items, int page, int size, long total, long runningCount) {
        super(items, page, size, total);
        this.runningCount = runningCount;
    }
}

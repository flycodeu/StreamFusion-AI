package com.streamfusion.platform.algorithm.catalog.pojo.vo;

import com.streamfusion.platform.common.pojo.vo.PageResultVo;

public record ScenarioUsageVo(boolean occupied, boolean historical, PageResultVo<Task> tasks) {
    public record Task(String id, String name, String desiredState) {}
}

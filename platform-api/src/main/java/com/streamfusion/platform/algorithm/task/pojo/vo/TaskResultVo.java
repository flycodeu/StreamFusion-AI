package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.LocalDateTime;

public record TaskResultVo(
        @Schema(description = "节点生成的检测事件唯一 ID") String eventId,
        @Schema(description = "任务 ID") String taskId,
        @Schema(description = "相机通道 ID") String cameraId,
        @Schema(description = "发布时冻结的任务版本号") String taskVersion,
        @Schema(description = "产生事件的任务内场景绑定 ID") String bindingId,
        @Schema(description = "本次实际执行的运行 ID") String runId,
        @Schema(description = "实际观察到画面的时间") LocalDateTime observedAt,
        @Schema(description = "可选的证据引用 ID") String evidenceRef,
        @Schema(description = "产生事件时的任务名称") String taskName,
        @Schema(description = "产生事件时的相机名称") String cameraName,
        @Schema(description = "产生事件时的场景名称") String scenarioName,
        @Schema(description = "稳定的场景编码") String scenarioCode,
        @Schema(description = "生产或影子运行模式") String runMode,
        @Schema(description = "观测时的直属分组 ID") String groupId,
        @Schema(description = "观测时的根分组 ID") String rootGroupId,
        @Schema(description = "异常类型编码") String reasonCode,
        @Schema(description = "检测置信度") BigDecimal confidence,
        @Schema(description = "标注图状态") String annotatedState) {

    @Schema(description = "标注图访问地址")
    public String getAnnotatedImageUrl() {
        return "READY".equals(annotatedState)
                ? "/api/algorithm/results/" + eventId + "/images/annotated"
                : null;
    }
}

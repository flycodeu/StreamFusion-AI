package com.streamfusion.platform.algorithm.task.pojo.vo;

import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;

public record TaskSummaryVo(
        @Schema(description = "任务 ID") String id,
        @Schema(description = "任务名称") String name,
        @Schema(description = "相机通道 ID") String cameraId,
        @Schema(description = "相机通道名称") String cameraName,
        @Schema(description = "任务配置选择的码流 ID") String streamProfileId,
        @Schema(description = "任务带框预览策略") String previewPolicy,
        @Schema(description = "编辑版本号，用于并发校验") String version,
        @Schema(description = "最近一次发布的配置版本") String publishedVersion,
        @Schema(description = "执行方已报告应用的配置版本") String appliedVersion,
        @Schema(description = "平台期望状态") String desiredState,
        @Schema(description = "平台依据节点回执和运行租约计算的实际状态") String actualState,
        @Schema(description = "当前任务状态的原因码") String reason,
        @Schema(description = "任务最近一次有效观察时间") LocalDateTime observedAt,
        @Schema(description = "当前绑定的检测场景名称列表") List<String> scenarios,
        @Schema(description = "任务运行方式（PRODUCTION 或 SHADOW）") String runMode,
        @Schema(description = "任务观察计划模式（CONTINUOUS、PATROL 或 INTERVAL）") String scheduleMode,
        @Schema(description = "推理分析分辨率，空值表示原画质") TaskConfigDto.Resolution inferenceResolution,
        @Schema(description = "当前运行的视频源健康快照，未收到有效上报时为空") SourceHealthVo sourceHealth) {}

package com.streamfusion.platform.algorithm.task.pojo.dto;

import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters.HitRule;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

public record TaskConfigDto(
        @Schema(description = "任务名称") @NotBlank @Size(max = 160) String name,
        @Schema(description = "是否使用自动生成的任务名称") Boolean automaticName,
        @Schema(description = "相机通道 ID") @NotBlank String cameraId,
        @Schema(description = "通道的码流档案 ID") String streamProfileId,
        @Schema(description = "指定的算法节点 ID，留空由平台分配")
                @Pattern(regexp = "[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")
                String targetNodeId,
        @Schema(description = "生产或影子运行模式") @NotNull RunMode runMode,
        @Schema(description = "任务观察计划") @NotNull @Valid Schedule schedule,
        @Schema(description = "推理采样方式与数值") @NotNull @Valid Sampling sampling,
        @Schema(description = "推理分析分辨率，留空表示按原画质分析") @Valid Resolution inferenceResolution,
        @Schema(description = "算法带框预览的输出策略") @NotNull PreviewPolicy previewPolicy,
        @Schema(description = "原图、标注图和前后录像的取证策略") @NotNull @Valid Evidence evidence,
        @Schema(description = "画区所用码流及原始帧尺寸") @Valid Frame referenceFrame,
        @Schema(description = "任务默认的归一化区域") @NotNull @Size(max = 16)
                List<@NotNull @Valid Region> defaultRegions,
        @Schema(description = "任务的场景绑定列表") @NotNull @Size(max = 32)
                List<@NotNull @Valid Binding> scenarios) {
    public enum RunMode {
        PRODUCTION,
        SHADOW
    }

    public enum PreviewPolicy {
        OFF,
        ON_DEMAND,
        ALWAYS
    }

    public enum ScheduleMode {
        CONTINUOUS,
        PATROL,
        INTERVAL
    }

    public enum SampleMode {
        FPS,
        EVERY_N_SECONDS
    }

    public enum RegionMode {
        INHERIT,
        FULL,
        CUSTOM
    }

    public enum RegionType {
        INCLUDE,
        EXCLUDE
    }

    public record Sampling(
            @Schema(description = "每秒采样帧数或每隔若干秒采一帧") @NotNull SampleMode mode,
            @Schema(description = "采样数值，依模式表示每秒帧数或相邻采样间隔秒数")
                    @NotNull
                    @DecimalMin("0.0001")
                    @DecimalMax("86400")
                    Double value) {
        public double fps() {
            return mode == SampleMode.FPS ? value : 1.0 / value;
        }
    }

    public record Schedule(
            @Schema(description = "持续、轮巡或定时观察模式") @NotNull ScheduleMode mode,
            @Schema(description = "两次观察起点之间的间隔秒数") @Min(1) @Max(604800) Integer intervalSeconds,
            @Schema(description = "每次观察的持续秒数") @Min(1) @Max(86400) Integer observeSeconds,
            @Schema(description = "每次观察需要的采样帧数") @Min(1) @Max(10000) Integer observeFrames,
            @Schema(description = "按帧数观察时的最长等待秒数") @Min(1) @Max(86400) Integer timeoutSeconds,
            @Schema(description = "按现场时间执行观察的日内时刻") @NotNull @Size(max = 48)
                    List<@NotNull LocalTime> times,
            @Schema(description = "每周允许观察的班次") @NotNull @Size(max = 32)
                    List<@NotNull @Valid Shift> shifts,
            @Schema(description = "扣除观察时间的停工区间") @NotNull @Size(max = 32)
                    List<@NotNull @Valid Break> shutdowns) {}

    public record Shift(
            @Schema(description = "班次开始日，周一为 1，周日为 7") @NotEmpty @Size(max = 7)
                    List<@NotNull @Min(1) @Max(7) Integer> days,
            @Schema(description = "班次开始的现场时刻") @NotNull LocalTime start,
            @Schema(description = "班次结束的现场时刻，可跨日") @NotNull LocalTime end) {}

    public record Break(
            @Schema(description = "停工开始的现场日期时间") @NotNull LocalDateTime start,
            @Schema(description = "停工结束的现场日期时间") @NotNull LocalDateTime end) {}

    public record Evidence(
            @Schema(description = "是否保存原始图像") @NotNull Boolean saveRawImage,
            @Schema(description = "是否保存标注图像") @NotNull Boolean saveAnnotatedImage,
            @Schema(description = "事件前录像秒数") @NotNull @Min(0) @Max(300) Integer preRecordSeconds,
            @Schema(description = "事件后录像秒数") @NotNull @Min(0) @Max(300)
                    Integer postRecordSeconds) {}

    public record Resolution(
            @Schema(description = "推理画面宽度，单位像素") @NotNull @Min(160) @Max(7680) Integer width,
            @Schema(description = "推理画面高度，单位像素") @NotNull @Min(90) @Max(4320) Integer height) {}

    public record Frame(
            @Schema(description = "相机通道 ID") @NotBlank String cameraId,
            @Schema(description = "通道的码流档案 ID") @NotBlank String streamProfileId,
            @Schema(description = "原始帧宽度，单位像素") @Min(1) @Max(32768) int width,
            @Schema(description = "原始帧高度，单位像素") @Min(1) @Max(32768) int height) {}

    public record Region(
            @Schema(description = "包含区域或排除区域") @NotNull RegionType type,
            @Schema(description = "按边界顺序排列的归一化顶点") @NotNull @Size(min = 3, max = 16)
                    List<@NotNull @Valid Point> points) {}

    public record Point(
            @Schema(description = "横向归一化坐标，范围 0～1") @NotNull @DecimalMin("0") @DecimalMax("1")
                    Double x,
            @Schema(description = "纵向归一化坐标，范围 0～1") @NotNull @DecimalMin("0") @DecimalMax("1")
                    Double y) {}

    public record Binding(
            @Schema(description = "任务内唯一的场景绑定 ID")
                    @NotBlank
                    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
                    String taskScenarioId,
            @Schema(description = "场景目录 ID") @NotBlank String scenarioId,
            @Schema(description = "推理采样方式与数值") @Valid Sampling sampling,
            @Schema(description = "跟踪处理帧率，单位帧/秒") @Min(0) @Max(120) int trackFps,
            @Schema(description = "场景置信度阈值") @DecimalMin("0.05") @DecimalMax("0.99")
                    Double confidence,
            @Schema(description = "持续满足条件多少秒后触发") @Min(0) @Max(86400) Integer holdSeconds,
            @Schema(description = "重复触发的冷却秒数") @Min(0) @Max(86400) Integer cooldownSeconds,
            @Schema(description = "目标与区域的命中判定规则") HitRule hitRule,
            @Schema(description = "以面积重叠判定时所需的比例") @DecimalMin("0.0001") @DecimalMax("1")
                    Double overlapFraction,
            @Schema(description = "继承默认区域、全画面或指定区域") @NotNull RegionMode regionMode,
            @Schema(description = "当前场景自行指定的区域列表") @NotNull @Size(max = 16)
                    List<@NotNull @Valid Region> regions,
            @Schema(description = "原图、标注图和前后录像的取证策略") @Valid Evidence evidence,
            @Schema(description = "本场景绑定显式覆盖的扩展字段，以场景定义的编码为键") @Size(max = 32)
                    java.util.Map<String, com.fasterxml.jackson.databind.JsonNode>
                            extraOverrides) {}
}

package com.streamfusion.platform.camera.status.plan;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.streamfusion.platform.camera.status.CameraStatusLayer;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 创建定时状态巡检计划请求参数。 */
public record CameraStatusPlanCommand(
        @Schema(description = "幂等请求编号") String clientRequestId,
        @Schema(description = "目标设备ID列表（最多2000项）") List<String> deviceIds,
        @Schema(description = "检查间隔（分钟，5-1440）") Integer intervalMinutes,
        @Schema(description = "持续时长（小时，1-168）") Integer durationHours,
        @Schema(description = "检查层级（CONTROL/MEDIA）") CameraStatusLayer layer,
        @Schema(description = "调度模式（POLLING/PARALLEL）") String dispatchMode,
        @Schema(description = "最大并发数（1-4，MEDIA 固定为1）") Integer parallelism,
        @Schema(description = "按分组范围创建时的分组ID列表") List<String> groupIds,
        @Schema(description = "复用的已有计划ID（与 groupIds 互斥）") String planId,
        @Schema(description = "是否在连接通过后继续校验直连视频") Boolean checkVideo,
        @Schema(description = "按设备指定的检查通道与码流覆盖项") List<Selection> targetSelections,
        @Schema(description = "巡检计划名称（1-80字符，可选）") String name) {
    @JsonAnySetter
    void rejectUnknown(String field, Object value) {
        throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
    }

    public record Selection(
            @Schema(description = "设备ID") String deviceId,
            @Schema(description = "实际检测通道ID") String channelId,
            @Schema(description = "检测码流ID") String streamProfileId) {
        @JsonAnySetter
        void rejectUnknown(String field, Object value) {
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        }
    }

    public CameraStatusPlanCommand(
            String clientRequestId,
            List<String> deviceIds,
            Integer intervalMinutes,
            Integer durationHours,
            CameraStatusLayer layer,
            String dispatchMode,
            Integer parallelism,
            List<String> groupIds,
            String planId,
            Boolean checkVideo,
            List<Selection> targetSelections) {
        this(
                clientRequestId,
                deviceIds,
                intervalMinutes,
                durationHours,
                layer,
                dispatchMode,
                parallelism,
                groupIds,
                planId,
                checkVideo,
                targetSelections,
                null);
    }

    public CameraStatusPlanCommand(
            String clientRequestId,
            List<String> deviceIds,
            Integer intervalMinutes,
            Integer durationHours,
            CameraStatusLayer layer,
            String dispatchMode,
            Integer parallelism,
            List<String> groupIds,
            String planId,
            Boolean checkVideo) {
        this(
                clientRequestId,
                deviceIds,
                intervalMinutes,
                durationHours,
                layer,
                dispatchMode,
                parallelism,
                groupIds,
                planId,
                checkVideo,
                null,
                null);
    }

    public CameraStatusPlanCommand(
            String clientRequestId,
            List<String> deviceIds,
            Integer intervalMinutes,
            Integer durationHours,
            CameraStatusLayer layer,
            String dispatchMode,
            Integer parallelism,
            List<String> groupIds,
            String planId) {
        this(
                clientRequestId,
                deviceIds,
                intervalMinutes,
                durationHours,
                layer,
                dispatchMode,
                parallelism,
                groupIds,
                planId,
                false);
    }

    public boolean includesVideo() {
        return Boolean.TRUE.equals(checkVideo);
    }

    public CameraStatusPlanCommand(
            String clientRequestId,
            List<String> deviceIds,
            Integer intervalMinutes,
            Integer durationHours) {
        this(
                clientRequestId,
                deviceIds,
                intervalMinutes,
                durationHours,
                CameraStatusLayer.CONTROL,
                "POLLING",
                1,
                null,
                null);
    }

    public CameraStatusLayer effectiveLayer() {
        return layer == null ? CameraStatusLayer.CONTROL : layer;
    }

    public String effectiveMode() {
        return dispatchMode == null ? "POLLING" : dispatchMode;
    }

    public int effectiveParallelism() {
        return parallelism == null ? 1 : parallelism;
    }
}

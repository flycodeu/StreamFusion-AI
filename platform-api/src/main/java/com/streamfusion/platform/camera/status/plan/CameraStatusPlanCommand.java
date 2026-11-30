package com.streamfusion.platform.camera.status.plan;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.streamfusion.platform.camera.status.CameraStatusLayer;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record CameraStatusPlanCommand(
        @Schema(description = "客户端请求编号，重试时沿用同一编号") String clientRequestId,
        @Schema(description = "设备ID列表，最多2000项") List<String> deviceIds,
        @Schema(description = "每台设备的检查间隔，5至1440分钟") Integer intervalMinutes,
        @Schema(description = "任务执行时长，1至168小时，不能短于检查间隔") Integer durationHours,
        @Schema(description = "CONTROL连接检查或MEDIA视频收帧") CameraStatusLayer layer,
        @Schema(description = "POLLING逐个执行或PARALLEL有界并行") String dispatchMode,
        @Schema(description = "任务最大并发请求，1至4；MEDIA固定为1。海康同源最多100通道合并为一次请求") Integer parallelism,
        @Schema(description = "按视频分组创建时的分组ID，包含子分组") List<String> groupIds,
        @Schema(description = "复用本人已有任务的固定通道范围；不能与groupIds同时提供") String planId,
        @Schema(description = "连接通过后检查直连视频；默认关闭，平台目标仅查询在线状态") Boolean checkVideo,
        @Schema(description = "每台设备可选的检测通道与码流覆盖，省略时使用自动代表；最多2000项")
                List<Selection> targetSelections,
        @Schema(description = "巡检任务名称，可选，1至80个字符") String name) {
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

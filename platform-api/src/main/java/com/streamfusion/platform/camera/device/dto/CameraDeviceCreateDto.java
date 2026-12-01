package com.streamfusion.platform.camera.device.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "新建设备，可在同一事务登记第一路通道")
public record CameraDeviceCreateDto(
        @Schema(description = "创建请求的幂等编号，重试沿用同值") String clientRequestId,
        @Schema(description = "本地设备名称，最多128字") String localName,
        @Schema(description = "设备类型 IPC、NVR、DVR、ENCODER 或 UNKNOWN", nullable = true)
                String deviceType,
        @Schema(description = "设备备注，最多500字", nullable = true) String remark,
        @Schema(description = "在同一事务登记的首路通道，可省略", nullable = true) CameraCreateDto firstChannel) {}

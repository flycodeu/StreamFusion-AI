package com.streamfusion.platform.camera.device.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** A device's list row. Fetch the channel detail for source settings and profiles. */
public record CameraDeviceChannelVo(
        @Schema(description = "本地通道ID") String channelId,
        @Schema(description = "本地通道名称") String name,
        @Schema(description = "通道管理状态") String lifecycle,
        @Schema(description = "当前默认预览码流ID", nullable = true) String defaultPreviewProfileId,
        @Schema(description = "通道编辑版本") String version,
        @Schema(description = "接入来源的厂商提示", nullable = true) String vendorHint,
        @Schema(description = "接入来源展示地址", nullable = true) CameraAddressVo accessAddress) {
    public static CameraDeviceChannelVo from(CameraVo channel) {
        return new CameraDeviceChannelVo(
                channel.cameraId(),
                channel.name(),
                channel.lifecycle(),
                channel.defaultPreviewProfileId(),
                channel.version(),
                channel.vendorHint(),
                channel.accessAddress());
    }
}

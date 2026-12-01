package com.streamfusion.platform.camera.device.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Schema(description = "在已有设备下登记通道")
public class CameraDeviceChannelCreateDto extends CameraCreateDto {
    @Schema(description = "父设备当前编辑版本")
    private String deviceVersion;
}

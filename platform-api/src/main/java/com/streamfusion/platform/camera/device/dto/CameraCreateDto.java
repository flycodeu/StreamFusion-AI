package com.streamfusion.platform.camera.device.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Schema(description = "创建待归档相机请求")
public class CameraCreateDto {
    @Schema(description = "复用的来源ID（与 connection 互斥）", nullable = true)
    private String sourceId;

    @Schema(description = "复用来源的当前版本（与 connection 互斥）", nullable = true)
    private String sourceVersion;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "手工建档连接参数（与 sourceId 互斥）", nullable = true)
    private CameraManualConnectionDto connection;

    @Schema(description = "幂等请求键（毫秒时间戳-UUID）", requiredMode = Schema.RequiredMode.REQUIRED)
    private String clientRequestId;

    @Schema(description = "相机名称", maxLength = 128, requiredMode = Schema.RequiredMode.REQUIRED)
    private String name;

    @Schema(description = "备注信息", maxLength = 500, nullable = true)
    private String remark;

    @Schema(description = "初始 RTSP 码流列表（0-8项）", nullable = true)
    private List<CameraInitialProfileDto> profiles;

    @Schema(description = "默认码流标识", nullable = true)
    private String defaultProfileClientKey;
}

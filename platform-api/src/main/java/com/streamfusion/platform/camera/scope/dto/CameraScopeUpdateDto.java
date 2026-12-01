package com.streamfusion.platform.camera.scope.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "账户相机数据范围整体替换命令")
public record CameraScopeUpdateDto(
        @Schema(description = "当前授权聚合版本，尚未保存时为0") String version,
        @Schema(description = "显式视频组授权ID集合，最多200个，动态包含全部后代") List<String> groupIds,
        @Schema(description = "显式设备授权ID集合，最多2000个；清空时传空数组") List<String> deviceIds) {
    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new IllegalArgumentException("Unexpected camera scope field: " + name);
    }
}

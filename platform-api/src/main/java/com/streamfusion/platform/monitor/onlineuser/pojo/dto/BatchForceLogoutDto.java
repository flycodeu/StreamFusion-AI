package com.streamfusion.platform.monitor.onlineuser.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Data;

@Data
@Schema(description = "批量强制下线请求")
public class BatchForceLogoutDto {
    @Schema(description = "待强退账号列表（最多50条）")
    private List<TargetItem> items;

    @Data
    @Schema(description = "强退目标账号与并发版本")
    public static class TargetItem {
        @Schema(description = "用户ID")
        private String userId;

        @Schema(description = "账号当前编辑版本")
        private String version;
    }
}

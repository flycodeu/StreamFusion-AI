package com.streamfusion.platform.monitor.onlineuser.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "批量强制下线结果")
public record BatchForceLogoutResultVo(
        @Schema(description = "强退成功的用户ID列表") List<String> succeededUserIds,
        @Schema(description = "强退失败的明细列表") List<FailedItem> failedItems) {
    @Schema(description = "强退失败单项说明")
    public record FailedItem(
            @Schema(description = "用户ID") String userId,
            @Schema(description = "错误码") String code,
            @Schema(description = "失败提示") String message) {}
}

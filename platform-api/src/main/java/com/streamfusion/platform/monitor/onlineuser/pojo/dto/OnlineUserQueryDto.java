package com.streamfusion.platform.monitor.onlineuser.pojo.dto;

import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@Schema(description = "在线用户分页查询条件")
public class OnlineUserQueryDto extends PageQueryDto {
    @Schema(description = "账号或昵称关键词")
    private String keyword;

    @Schema(description = "登录来源IP关键词")
    private String sourceIp;

    @Schema(description = "来源区域类型：LOOPBACK、PRIVATE、LINK_LOCAL、LOCAL_NETWORK、PUBLIC、UNKNOWN")
    private String regionType;
}

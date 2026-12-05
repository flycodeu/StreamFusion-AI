package com.streamfusion.platform.monitor.onlineuser.pojo.vo;

import com.streamfusion.platform.system.user.pojo.vo.DepartmentVo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "在线用户会话信息")
public record OnlineUserVo(
        @Schema(description = "会话记录ID（非凭证Token）") String sessionRecordId,
        @Schema(description = "用户ID") String userId,
        @Schema(description = "登录账号") String username,
        @Schema(description = "昵称") String nickname,
        @Schema(description = "用户编辑版本") String userVersion,
        @Schema(description = "是否超级管理员") boolean isSuperAdmin,
        @Schema(description = "是否为当前登录本人") boolean isCurrentUser,
        @Schema(description = "是否允许执行强退") boolean canForceLogout,
        @Schema(description = "所属部门列表") List<DepartmentVo> departments,
        @Schema(description = "登录来源IP") String sourceIp,
        @Schema(description = "来源区域分类") String regionType,
        @Schema(description = "登录地点") String region,
        @Schema(description = "浏览器") String browser,
        @Schema(description = "操作系统") String os,
        @Schema(description = "登录时间") Instant loginAt,
        @Schema(description = "最后活跃时间") Instant lastActivityAt,
        @Schema(description = "会话持续秒数") long durationSeconds) {}

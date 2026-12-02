package com.streamfusion.platform.system.auth.pojo.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.streamfusion.platform.system.access.pojo.vo.RoleVo;
import com.streamfusion.platform.system.menu.pojo.vo.MenuRouteVo;
import com.streamfusion.platform.system.user.pojo.vo.UserProfileVo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 当前登录用户资料和授权结果。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "当前登录用户资料和授权结果")
public class AuthUserVo {
    @Schema(description = "当前用户个人资料")
    private UserProfileVo user;

    /** 待改密会话返回空列表。 */
    @Schema(description = "功能模块列表")
    private List<String> modules;

    @Schema(description = "角色列表")
    private List<RoleVo> roles;

    @Schema(description = "页面路由树")
    private List<MenuRouteVo> routes;

    @JsonProperty("isSuperAdmin")
    @Schema(description = "超级管理员状态")
    private boolean superAdmin;
}

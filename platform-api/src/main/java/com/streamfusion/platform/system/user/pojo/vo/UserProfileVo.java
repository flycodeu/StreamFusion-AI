package com.streamfusion.platform.system.user.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 当前用户个人资料响应对象。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "当前用户个人资料")
public class UserProfileVo {
    @Schema(description = "用户ID")
    private String id;

    @Schema(description = "登录账号")
    private String username;

    @Schema(description = "昵称")
    private String nickname;

    @Schema(description = "头像标识")
    private String avatarKey;

    @Schema(description = "联系电话")
    private String phone;

    @Schema(description = "联系邮箱")
    private String email;

    /** 0未设置，1男，2女。 */
    @Schema(description = "性别")
    private Integer gender;

    /** 0待改密，1正常，2停用。 */
    @Schema(description = "账号状态")
    private Integer status;

    @Schema(description = "是否必须先修改密码")
    private Boolean mustChangePassword;

    @Schema(description = "编辑版本")
    private String version;
}

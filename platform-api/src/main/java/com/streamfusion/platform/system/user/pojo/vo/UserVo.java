package com.streamfusion.platform.system.user.pojo.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.streamfusion.platform.system.access.pojo.vo.RoleVo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 用户详情响应对象。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "用户详情")
public class UserVo {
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

    @Schema(description = "所属部门")
    private List<DepartmentVo> departments;

    @Schema(description = "当前有效角色")
    private List<RoleVo> roles;

    @Schema(description = "编辑版本")
    private String version;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @ToString.Exclude
    @Schema(description = "本次创建或重置成功的临时密码，仅当次返回")
    private String temporaryPassword;

    @Schema(description = "错误密码登录限制截止时间，与手动停用状态独立")
    private Instant lockedUntil;

    @Schema(description = "当前是否处于错误密码临时登录限制")
    private boolean loginRestricted;
}

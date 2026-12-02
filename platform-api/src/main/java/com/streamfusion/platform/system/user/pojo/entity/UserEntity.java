package com.streamfusion.platform.system.user.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 用户持久化实体，仅用于数据库访问，不直接作为接口返回。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("sys_user")
public class UserEntity {
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    private String username;

    /** 带版本与独立随机盐的单向密码哈希，不对外返回。 */
    @JsonIgnore @ToString.Exclude private String password;

    private String nickname;

    private String avatarKey;

    private String phone;

    private String email;

    /** 0未设置，1男，2女。 */
    private Integer gender;

    /** 0待改密，1正常，2停用。 */
    private Integer status;

    private Boolean mustChangePassword;

    /** 会话安全版本，安全事件递增。 */
    private Long sessionVersion;

    private Integer failedLoginCount;

    private LocalDateTime lockedUntil;

    private Long version;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    private Long createdBy;

    private Long updatedBy;
}

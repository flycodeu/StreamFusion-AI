package com.streamfusion.platform.audit.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 安全操作审计的持久化实体，仅用于数据库读写。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("sys_operation_log")
public class OperationLogEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long actorId;

    private String targetType;

    private Long targetId;

    private String action;

    /** SUCCESS / FAILURE / DENIED */
    private String result;

    private String reasonCode;

    /** 白名单字段及关联摘要（JSON 格式）。 */
    private String changes;

    private String traceId;

    private LocalDateTime createdAt;

    private String sourceIp;

    private String clientSummary;
}

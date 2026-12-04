package com.streamfusion.platform.algorithm.task.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("algo_task")
public class AlgorithmTaskEntity {
    @TableId(value = "id", type = IdType.INPUT)
    private Long id;

    private Long cameraId;
    private Long streamProfileId;
    private String name;
    private String draftJson;
    private Long version;
    private Long publishedVersion;
    private String desiredState;
    private String actualState;
    private Long activeAssignmentId;
    private Long appliedVersion;
    private String reason;
    private LocalDateTime observedAt;
    private Long createdBy;
    private Long updatedBy;
    private LocalDateTime updatedAt;
}

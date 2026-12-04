package com.streamfusion.platform.algorithm.task.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("algo_node")
public class AlgorithmNodeEntity {
    @TableId(value = "node_id", type = IdType.INPUT)
    private String nodeId;

    private String instanceId;
    private String name;
    private String scenarioCodes;
    private LocalDateTime lastHeartbeatAt;
    private Long assignmentRevision;
}

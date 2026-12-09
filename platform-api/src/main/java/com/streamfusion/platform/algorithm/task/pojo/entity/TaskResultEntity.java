package com.streamfusion.platform.algorithm.task.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("algo_task_result")
public class TaskResultEntity {
    @TableId(value = "event_id", type = IdType.INPUT)
    private String eventId;

    private Long assignmentId;
    private Long taskVersion;
    private String bindingId;
    private LocalDateTime observedAt;
    private String evidenceRef;
    private String taskName;
    private String cameraName;
    private String scenarioName;
    private String scenarioCode;
    private String runMode;
    private Long groupId;
    private Long rootGroupId;
    private String groupPathJson;
    private Long taskId;
    private Long cameraId;
    private String runId;
    private Long assignmentEpoch;
    private String sourceNodeId;
    private String sourceNodeName;
    private String sourceInstanceId;
    private LocalDateTime receivedAt;
    private String annotatedState;
}

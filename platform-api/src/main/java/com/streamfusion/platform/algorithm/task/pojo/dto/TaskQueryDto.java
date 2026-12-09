package com.streamfusion.platform.algorithm.task.pojo.dto;

import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Schema(description = "算法任务分页查询")
public class TaskQueryDto extends PageQueryDto {
    @Schema(description = "任务名称关键词")
    private String keyword;

    @Schema(description = "相机通道 ID")
    private String cameraId;

    @Schema(description = "相机分组 ID，包含下级分组")
    private String groupId;

    @Schema(description = "场景 ID")
    private String scenarioId;

    @Schema(description = "相机名称关键词")
    private String cameraName;

    @Schema(description = "场景名称或编码关键词")
    private String scenarioName;

    @Schema(description = "期望状态")
    private String desired;

    @Schema(description = "实际状态")
    private String actual;

    @Schema(description = "当前分配节点 ID")
    @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private String nodeId;
}

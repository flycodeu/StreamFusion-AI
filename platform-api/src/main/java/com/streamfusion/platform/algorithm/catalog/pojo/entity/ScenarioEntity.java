package com.streamfusion.platform.algorithm.catalog.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("algo_scenario")
public class ScenarioEntity {
    @TableId(type = IdType.INPUT)
    private Long id;

    private String scenarioCode;
    private String name;
    private String category;
    private String defaultsJson;
    private Boolean enabled;
    private Long version;
    private Long createdBy;
    private Long updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

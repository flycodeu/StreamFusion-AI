package com.streamfusion.platform.algorithm.catalog.pojo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("algo_scenario_category")
public class ScenarioCategoryEntity {
    @TableId(type = IdType.INPUT)
    private Long id;

    private String code;
    private String name;
    private Long version;
}

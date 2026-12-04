package com.streamfusion.platform.algorithm.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmNodeEntity;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AlgorithmNodeMapper extends BaseMapper<AlgorithmNodeEntity> {
    List<AlgorithmNodeEntity> lockNode(@Param("node") String node);

    List<AlgorithmNodeEntity> candidates(
            @Param("since") LocalDateTime since, @Param("target") String target);

    List<Long> revisions(@Param("node") String node, @Param("instance") String instance);

    int advanceRevision(@Param("node") String node);

    int heartbeat(
            @Param("now") LocalDateTime now,
            @Param("node") String node,
            @Param("instance") String instance);
}

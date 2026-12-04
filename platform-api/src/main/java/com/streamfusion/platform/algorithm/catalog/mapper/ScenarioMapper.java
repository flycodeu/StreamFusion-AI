package com.streamfusion.platform.algorithm.catalog.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.streamfusion.platform.algorithm.catalog.pojo.entity.ScenarioEntity;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioUsageVo;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ScenarioMapper extends BaseMapper<ScenarioEntity> {
    record SceneRow(
            String id,
            String scenarioCode,
            String name,
            String category,
            String categoryName,
            boolean enabled,
            String version,
            String createdBy,
            String updatedBy,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            String defaultsJson) {}

    record PublishedBinding(String bindingId, String scenarioCode, String defaultsJson) {}

    List<PublishedBinding> publishedBindings(
            @Param("task") long task, @Param("version") long version);

    boolean occupied(@Param("id") long id);

    boolean historical(@Param("id") long id);

    int archive(@Param("id") long id, @Param("actor") long actor);

    IPage<ScenarioUsageVo.Task> usageTasks(
            Page<ScenarioUsageVo.Task> page,
            @Param("id") long id,
            @Param("visibility") CameraAccessService.Visibility visibility);

    SceneRow find(@Param("id") long id);

    Long lockId(@Param("id") long id);

    IPage<SceneRow> list(
            Page<SceneRow> page,
            @Param("pattern") String pattern,
            @Param("category") String category,
            @Param("enabled") Boolean enabled);

    List<ScenarioEntity> sceneOptions(
            @Param("pattern") String pattern,
            @Param("size") int size,
            @Param("offset") long offset);

    List<ScenarioEntity> scenesById(@Param("ids") List<Long> ids);
}

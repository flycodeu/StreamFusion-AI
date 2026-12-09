package com.streamfusion.platform.camera.locator.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CameraLocatorMapper extends BaseMapper<CameraLocatorEntity> {
    String WITH_PROFILE =
            "SELECT l.*,p.external_profile_key FROM camera_profile_locator l "
                    + "JOIN camera_stream_profile p ON p.id=l.profile_id AND p.source_id=l.source_id ";

    @Select(WITH_PROFILE + "WHERE l.profile_id=#{id}")
    CameraLocatorEntity withProfile(long id);

    @Select(
            "<script>"
                    + WITH_PROFILE
                    + "WHERE l.profile_id IN "
                    + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach></script>")
    List<CameraLocatorEntity> withProfiles(@Param("ids") Collection<Long> ids);

    @Select(WITH_PROFILE + "WHERE l.source_id=#{sourceId} ORDER BY l.profile_id FOR UPDATE")
    List<CameraLocatorEntity> lockSourceLocators(long sourceId);
}

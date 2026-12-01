package com.streamfusion.platform.camera.device.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.streamfusion.platform.camera.device.entity.CameraDeviceEntity;
import com.streamfusion.platform.camera.scope.CameraAccessService.Visibility;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CameraDeviceMapper extends BaseMapper<CameraDeviceEntity> {
    IPage<CameraDeviceGroupRow> pageVisibleDevices(
            Page<CameraDeviceGroupRow> page,
            @Param("filter") CameraChannelMapper.Filter filter,
            @Param("visibility") Visibility visibility);

    long visible(@Param("id") long id, @Param("visibility") Visibility visibility);

    @Select("SELECT MIN(source_id) FROM camera_device_source WHERE device_id=#{id}")
    Long firstSourceId(@Param("id") long id);
}

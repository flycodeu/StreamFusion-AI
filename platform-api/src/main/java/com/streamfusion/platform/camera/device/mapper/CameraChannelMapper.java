package com.streamfusion.platform.camera.device.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.scope.CameraAccessService.Visibility;
import com.streamfusion.platform.camera.status.query.CameraStatusPageRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface CameraChannelMapper extends BaseMapper<CameraChannelEntity> {
    List<CameraStatusPageRow> statusSelectedChannels(
            @Param("ids") List<Long> ids, @Param("visibility") Visibility visibility);

    IPage<CameraDeviceGroupRow> patrolDevicePage(
            Page<CameraDeviceGroupRow> page,
            @Param("groupIds") List<Long> groupIds,
            @Param("name") String name,
            @Param("visibility") Visibility visibility);

    record Filter(
            String name, Long sourceId, String adapterType, String lifecycle, List<Long> groups) {}

    IPage<CameraAssetRow> pageVisible(
            Page<CameraAssetRow> page,
            @Param("filter") Filter filter,
            @Param("visibility") Visibility visibility);

    IPage<CameraAssetRow> pageDeviceChannels(
            Page<CameraAssetRow> page,
            @Param("deviceId") long deviceId,
            @Param("filter") Filter filter,
            @Param("visibility") Visibility visibility);

    long countFailedDevices(
            @Param("visibility") Visibility visibility,
            @Param("upstreamKinds") List<String> upstreamKinds);

    IPage<CameraStatusPageRow> pageDeviceStatus(
            Page<CameraStatusPageRow> page,
            @Param("name") String name,
            @Param("observation") String observation,
            @Param("layer") String layer,
            @Param("upstreamKinds") List<String> upstreamKinds,
            @Param("visibility") Visibility visibility);

    IPage<CameraDeviceGroupRow> previewDevicePage(
            Page<CameraDeviceGroupRow> page,
            @Param("name") String name,
            @Param("kinds") List<String> kinds,
            @Param("visibility") Visibility visibility);

    IPage<CameraStatusPageRow> previewDeviceChannels(
            Page<CameraStatusPageRow> page,
            @Param("deviceId") long deviceId,
            @Param("kinds") List<String> kinds,
            @Param("visibility") Visibility visibility);

    CameraStatusPageRow previewChannel(
            @Param("channelId") long channelId,
            @Param("kinds") List<String> kinds,
            @Param("visibility") Visibility visibility);

    CameraAssetRow visible(@Param("id") long id, @Param("visibility") Visibility visibility);

    List<CameraStatusPageRow> statusRepresentatives(
            @Param("deviceIds") List<Long> deviceIds,
            @Param("groupIds") List<Long> groupIds,
            @Param("visibility") Visibility visibility,
            @Param("limit") int limit);
}

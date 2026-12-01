package com.streamfusion.platform.camera.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CameraSourceMapper extends BaseMapper<CameraSourceEntity> {
    @org.apache.ibatis.annotations.Select(
            "SELECT COUNT(*) FROM camera_channel_source WHERE source_id=#{sourceId}")
    long channelCount(long sourceId);

    @org.apache.ibatis.annotations.Select(
            "SELECT COUNT(*) FROM camera_channel_source b JOIN camera_channel c ON c.id=b.channel_id "
                    + "WHERE b.source_id=#{sourceId} AND (c.mapping_origin='ADAPTER' "
                    + "OR EXISTS(SELECT 1 FROM camera_stream_profile p "
                    + "WHERE p.channel_id=b.channel_id AND p.source_id=b.source_id))")
    long boundChannelCount(long sourceId);

    @org.apache.ibatis.annotations.Select(
            "<script>SELECT DISTINCT b.source_id FROM camera_channel_source b JOIN camera_channel c ON c.id=b.channel_id WHERE b.source_id IN "
                    + "<foreach collection='sourceIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
                    + "AND (c.mapping_origin='ADAPTER' "
                    + "OR EXISTS(SELECT 1 FROM camera_stream_profile p WHERE p.channel_id=b.channel_id AND p.source_id=b.source_id))</script>")
    java.util.Set<Long> sourcesWithBoundChannels(
            @org.apache.ibatis.annotations.Param("sourceIds") java.util.List<Long> sourceIds);

    @org.apache.ibatis.annotations.Select(
            "<script>SELECT DISTINCT source_id FROM camera_channel_source WHERE source_id IN <foreach collection='sourceIds' item='id' open='(' separator=',' close=')'>#{id}</foreach></script>")
    java.util.Set<Long> sourcesWithChannels(
            @org.apache.ibatis.annotations.Param("sourceIds") java.util.List<Long> sourceIds);

    @org.apache.ibatis.annotations.Select(
            """
            SELECT COUNT(DISTINCT device_id) FROM camera_device_source WHERE source_id=#{sourceId}
            """)
    long deviceCount(long sourceId);
}

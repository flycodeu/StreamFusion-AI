package com.streamfusion.platform.camera.source.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CameraSourceBindingMapper {
    @Select(
            """
            SELECT device_id FROM camera_device_source
            WHERE source_id=#{sourceId} AND external_device_key=#{externalKey}
            """)
    Long deviceId(long sourceId, String externalKey);

    @Insert(
            """
            INSERT INTO camera_device_source (source_id,external_device_key,device_id)
            VALUES (#{sourceId},#{externalKey},#{deviceId})
            """)
    int bindDevice(long sourceId, String externalKey, long deviceId);

    @Insert(
            """
            INSERT INTO camera_channel_source (source_id,external_channel_key,channel_id)
            VALUES (#{sourceId},#{externalKey},#{channelId})
            """)
    int bindChannel(long sourceId, String externalKey, long channelId);

    @Select(
            """
            <script>
            SELECT binding.external_channel_key,binding.channel_id FROM camera_channel_source binding
            WHERE binding.source_id=#{sourceId} AND binding.external_channel_key IN
            <foreach collection="keys" item="key" open="(" separator="," close=")">#{key}</foreach>
            </script>
            """)
    List<ChannelBinding> importedChannels(long sourceId, List<String> keys);

    record ChannelBinding(String externalChannelKey, long channelId) {}

    @Select(
            """
            SELECT external_channel_key FROM camera_channel_source
            WHERE source_id=#{sourceId} AND channel_id=#{channelId}
            """)
    String channelKey(long sourceId, long channelId);

    @Update(
            """
            UPDATE camera_channel_source SET external_channel_key=#{newKey}
            WHERE source_id=#{sourceId} AND channel_id=#{channelId}
            AND external_channel_key=#{oldKey}
            """)
    int replaceChannelKey(long sourceId, long channelId, String oldKey, String newKey);
}

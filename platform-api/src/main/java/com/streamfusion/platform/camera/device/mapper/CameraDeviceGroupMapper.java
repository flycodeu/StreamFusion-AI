package com.streamfusion.platform.camera.device.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CameraDeviceGroupMapper {
    @Select("SELECT group_id FROM camera_device_group WHERE device_id=#{deviceId}")
    Long groupOf(long deviceId);

    default List<Long> groupsOf(long deviceId) {
        Long group = groupOf(deviceId);
        return group == null ? List.of() : List.of(group);
    }

    @Select(
            "SELECT user_id FROM camera_user_device_grant WHERE device_id=#{deviceId} ORDER BY user_id LIMIT 10001")
    List<Long> directUsers(long deviceId);

    @Insert("INSERT INTO camera_device_group (device_id,group_id) VALUES(#{deviceId},#{groupId})")
    int add(long deviceId, long groupId);

    @Delete("DELETE FROM camera_device_group WHERE device_id=#{deviceId} AND group_id=#{groupId}")
    int remove(long deviceId, long groupId);
}

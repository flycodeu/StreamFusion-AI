package com.streamfusion.platform.camera.scope.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.camera.scope.CameraAccessService.Visibility;
import com.streamfusion.platform.camera.scope.entity.CameraUserScopeEntity;
import com.streamfusion.platform.system.user.pojo.entity.UserEntity;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface CameraScopeMapper extends BaseMapper<CameraUserScopeEntity> {
    List<Long> grantedGroups(@Param("userId") long userId);

    List<Long> grantedDevices(@Param("userId") long userId);

    List<CameraChannelScopeRow> devices(@Param("ids") List<Long> ids);

    List<CameraChannelScopeRow> deviceGroups(@Param("ids") List<Long> ids);

    List<CameraGroupDeviceRow> visibleGroupDevices(@Param("visibility") Visibility visibility);

    long visibleDeviceCount(
            @Param("visibility") Visibility visibility, @Param("enabledOnly") boolean enabledOnly);

    long deviceGrantCount(@Param("deviceId") long deviceId);

    int addDevice(
            @Param("userId") long userId,
            @Param("deviceId") long deviceId,
            @Param("actorId") long actorId,
            @Param("now") LocalDateTime now);

    int removeDevice(@Param("userId") long userId, @Param("deviceId") long deviceId);

    List<CameraChannelScopeRow> deviceMembersForImpact(@Param("cameraId") long cameraId);

    CameraChannelScopeRow channel(@Param("id") long id);

    long visibleCamera(@Param("id") long id, @Param("visibility") Visibility visibility);

    long enabledOwner(@Param("id") long channelId);

    @Select(
            "SELECT COUNT(*) FROM camera_channel WHERE id=#{id} AND recording_allowed=1 AND lifecycle='ENABLED'")
    int recordingAllowed(@Param("id") long channelId);

    @Select(
            "SELECT id FROM camera_channel WHERE id=#{id} AND recording_allowed=1 AND lifecycle='ENABLED' FOR UPDATE")
    Long lockRecordingGrant(@Param("id") long channelId);

    long visibleCount(
            @Param("groupIds") List<Long> groups, @Param("visibility") Visibility visibility);

    List<UserEntity> userOptions(
            @Param("name") String name, @Param("offset") long offset, @Param("size") int size);

    long userOptionCount(@Param("name") String name);

    List<CameraChannelScopeRow> cameraOptions(
            @Param("name") String name,
            @Param("groupIds") List<Long> groupIds,
            @Param("offset") long offset,
            @Param("size") int size);

    long cameraOptionCount(@Param("name") String name, @Param("groupIds") List<Long> groupIds);

    List<CameraUserScopeEntity> scopeVersions();

    List<String> authorizationRevisions();

    List<Long> usersForGroups(@Param("groups") List<Long> groups);

    List<CameraChannelScopeRow> channelsInGroups(@Param("groups") List<Long> groups);

    List<Long> deviceIdsInGroups(@Param("groups") List<Long> groups);

    List<CameraGrantRow> deviceGrantsForImpact(@Param("devices") List<Long> devices);

    List<CameraGrantRow> groupGrantsForImpact(@Param("groups") List<Long> groups);

    int addGroup(
            @Param("userId") long userId,
            @Param("groupId") long groupId,
            @Param("actorId") long actorId,
            @Param("now") LocalDateTime now);

    int removeGroup(@Param("userId") long userId, @Param("groupId") long groupId);
}

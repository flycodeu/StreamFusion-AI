package com.streamfusion.platform.monitor.overview.mapper;

import com.streamfusion.platform.camera.scope.CameraAccessService;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MonitorOverviewMapper {
    long countVisibleDevices(@Param("visibility") CameraAccessService.Visibility visibility);

    long countVisibleChannels(@Param("visibility") CameraAccessService.Visibility visibility);

    long countVisibleGroups(@Param("visibility") CameraAccessService.Visibility visibility);

    List<MonitorOverviewRows.LabelCount> channelLifecycleCounts(
            @Param("visibility") CameraAccessService.Visibility visibility);

    List<MonitorOverviewRows.ObservationRow> channelObservationCounts(
            @Param("visibility") CameraAccessService.Visibility visibility,
            @Param("upstreamKinds") List<String> upstreamKinds);

    List<MonitorOverviewRows.LabelCount> deviceBrandCounts(
            @Param("visibility") CameraAccessService.Visibility visibility);

    List<MonitorOverviewRows.LabelCount> deviceAccessCategoryCounts(
            @Param("visibility") CameraAccessService.Visibility visibility);

    List<MonitorOverviewRows.LabelCount> todayOperationCounts(@Param("since") LocalDateTime since);

    long countLoginsSince(@Param("since") LocalDateTime since);

    long countActiveIpBlocks();

    List<MonitorOverviewRows.DailyOperationRow> dailyOperationCounts(
            @Param("since") LocalDateTime since);

    List<MonitorOverviewRows.DailyCountRow> dailyLoginCounts(@Param("since") LocalDateTime since);

    List<MonitorOverviewRows.LabelCount> topOperationTargetTypes(
            @Param("since") LocalDateTime since, @Param("limit") int limit);

    List<MonitorOverviewRows.FailureRow> recentOperationFailures(@Param("limit") int limit);

    MonitorOverviewRows.UserCountRow userCounts(@Param("now") LocalDateTime now);

    long countDepartments();

    MonitorOverviewRows.RoleCountRow roleCounts();

    MonitorOverviewRows.MenuPageCountRow menuPageCounts();

    long countCameraScopeAccounts();
}

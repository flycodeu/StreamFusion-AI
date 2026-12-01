package com.streamfusion.platform.system.access.query;

import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.system.department.service.DepartmentService;
import com.streamfusion.platform.system.user.pojo.vo.DepartmentVo;
import java.time.Clock;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class AccessQueryIdentities {
    private final DepartmentService departments;
    private final Clock clock;

    List<AccessQueryViews.UserIdentity> list(List<? extends AccessQueryRows.UserRow> rows) {
        if (rows.isEmpty()) return List.of();
        Map<Long, List<DepartmentVo>> assigned = new HashMap<>();
        List<Long> ids = rows.stream().map(AccessQueryRows.UserRow::getId).distinct().toList();
        for (int start = 0; start < ids.size(); start += 500) {
            assigned.putAll(
                    departments.forUsers(ids.subList(start, Math.min(ids.size(), start + 500))));
        }
        return rows.stream().map(row -> user(row, assigned)).toList();
    }

    Map<Long, AccessQueryViews.UserIdentity> byId(List<? extends AccessQueryRows.UserRow> rows) {
        Map<Long, AccessQueryViews.UserIdentity> result = new LinkedHashMap<>();
        for (var identity : list(rows)) result.put(Long.parseLong(identity.id()), identity);
        return result;
    }

    private AccessQueryViews.UserIdentity user(
            AccessQueryRows.UserRow row, Map<Long, List<DepartmentVo>> assigned) {
        boolean mustChange =
                row.getStatus() == 0 || Boolean.TRUE.equals(row.getMustChangePassword());
        boolean loginRestricted =
                row.getLockedUntil() != null
                        && row.getLockedUntil().isAfter(PlatformTime.now(clock));
        return new AccessQueryViews.UserIdentity(
                row.getId().toString(),
                row.getUsername(),
                row.getNickname(),
                row.getStatus(),
                mustChange,
                loginRestricted,
                row.getStatus() == 1 && !mustChange,
                assigned.getOrDefault(row.getId(), List.of()).stream()
                        .map(
                                department ->
                                        new AccessQueryViews.DepartmentIdentity(
                                                department.getId(), department.getName()))
                        .toList());
    }
}

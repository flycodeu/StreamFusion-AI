package com.streamfusion.platform.camera.scope;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.camera.group.CameraGroupTree;
import com.streamfusion.platform.camera.group.mapper.CameraGroupMapper;
import com.streamfusion.platform.camera.request.CameraInputRules;
import com.streamfusion.platform.camera.scope.dto.CameraScopeUpdateDto;
import com.streamfusion.platform.camera.scope.entity.CameraUserScopeEntity;
import com.streamfusion.platform.camera.scope.mapper.CameraChannelScopeRow;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.camera.scope.vo.CameraScopeUserVo;
import com.streamfusion.platform.camera.scope.vo.CameraScopeVo;
import com.streamfusion.platform.common.exception.*;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.*;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.department.service.DepartmentService;
import com.streamfusion.platform.system.user.service.UserService;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
public class CameraScopeService {
    private final CameraScopeMapper scopes;
    private final CameraGroupMapper groups;
    private final CameraAccessService access;
    private final AccessService identities;
    private final UserService users;
    private final DepartmentService departments;
    private final AuditService audit;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CameraScopeVo get(String userId) {
        access.requireSuper(access.readActor());
        long uid = CameraInputRules.id(userId);
        if (users.getById(uid) == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return read(uid);
    }

    private CameraScopeVo read(long uid) {
        boolean admin = identities.isSuperAdmin(uid);
        var row = scopes.selectById(uid);
        var tree = new CameraGroupTree(groups.allBounded());
        var gids = scopes.grantedGroups(uid);
        var dids = scopes.grantedDevices(uid);
        if (gids.size() > 200 || dids.size() > 2000) throw CameraInputRules.conflict();
        var visibility = new CameraAccessService.Visibility(admin, uid, tree.descendants(gids));
        var groupViews =
                gids.stream()
                        .map(
                                id -> {
                                    var g = tree.require(id);
                                    return Map.<String, Object>of(
                                            "groupId",
                                            id.toString(),
                                            "name",
                                            g.getName(),
                                            "path",
                                            tree.path(id));
                                })
                        .toList();
        var deviceViews = cameraViews(scopes.devices(dids), tree);
        return new CameraScopeVo(
                Long.toString(uid),
                row == null ? "0" : row.getVersion().toString(),
                admin ? "ALL" : "CUSTOM",
                gids.stream().map(Object::toString).toList(),
                dids.stream().map(Object::toString).toList(),
                groupViews,
                deviceViews,
                Map.of(
                        "effectiveDeviceCount",
                        scopes.visibleDeviceCount(visibility, false),
                        "enabledDeviceCount",
                        scopes.visibleDeviceCount(visibility, true),
                        "computedAt",
                        clock.instant()),
                row == null ? null : row.getUpdatedAt().atZone(PlatformTime.ZONE).toInstant(),
                row == null ? null : CameraInputRules.strOrNull(row.getUpdatedBy()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CameraScopeVo update(
            String userId, CameraScopeUpdateDto input, AuditContextDto context) {
        if (input == null) throw CameraInputRules.invalid();
        long uid = CameraInputRules.id(userId),
                expected = DecimalInput.version(input.version(), "version");
        var desiredGroups = ids(input.groupIds(), 200, "groupIds");
        var desiredDevices = Set.copyOf(ids(input.deviceIds(), 2000, "deviceIds"));
        var actor = access.lockActor();
        access.requireSuper(actor);
        if (users.lockById(uid) == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        if (identities.isSuperAdmin(uid)) throw BusinessException.error(ErrorCode.FORBIDDEN);
        var row = scopes.selectById(uid);
        long current = row == null ? 0 : row.getVersion();
        if (expected != current) throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        var tree = new CameraGroupTree(groups.allBounded());
        desiredGroups.forEach(tree::require);
        Set<Long> oldGroups = Set.copyOf(scopes.grantedGroups(uid));
        Set<Long> oldDevices = Set.copyOf(scopes.grantedDevices(uid));
        var deviceRows = scopes.devices(List.copyOf(desiredDevices));
        if (deviceRows.size() != desiredDevices.size()) throw CameraInputRules.invalid();
        for (var device : deviceRows)
            if (!oldDevices.contains(device.getDeviceId())
                    && !"ENABLED".equals(device.getLifecycle())) throw CameraInputRules.invalid();
        var newGroups = Set.copyOf(desiredGroups);
        if (oldGroups.equals(newGroups) && oldDevices.equals(desiredDevices)) return read(uid);
        VersionCounter.requireIncrementable(current);
        LocalDateTime now = PlatformTime.now(clock);
        if (row == null) {
            row = new CameraUserScopeEntity();
            row.setUserId(uid);
            row.setVersion(0L);
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            row.setCreatedBy(actor.userId());
            row.setUpdatedBy(actor.userId());
            scopes.insert(row);
        }
        Set<Long> addedGroups = difference(newGroups, oldGroups),
                removedGroups = difference(oldGroups, newGroups);
        Set<Long> addedDevices = difference(desiredDevices, oldDevices),
                removedDevices = difference(oldDevices, desiredDevices);
        removedGroups.stream().sorted().forEach(g -> scopes.removeGroup(uid, g));
        removedDevices.stream().sorted().forEach(d -> scopes.removeDevice(uid, d));
        addedGroups.stream().sorted().forEach(g -> scopes.addGroup(uid, g, actor.userId(), now));
        addedDevices.stream().sorted().forEach(d -> scopes.addDevice(uid, d, actor.userId(), now));
        if (scopes.update(
                        null,
                        new LambdaUpdateWrapper<CameraUserScopeEntity>()
                                .eq(CameraUserScopeEntity::getUserId, uid)
                                .eq(CameraUserScopeEntity::getVersion, current)
                                .set(CameraUserScopeEntity::getVersion, current + 1)
                                .set(CameraUserScopeEntity::getUpdatedAt, now)
                                .set(CameraUserScopeEntity::getUpdatedBy, actor.userId()))
                != 1) throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        audit.record(
                actor.userId(),
                "CAMERA_SCOPE",
                uid,
                "CAMERA_SCOPE_UPDATE",
                "SUCCESS",
                null,
                context,
                Map.of(
                        "beforeVersion",
                        Long.toString(current),
                        "afterVersion",
                        Long.toString(current + 1),
                        "addedGroupCount",
                        Integer.toString(addedGroups.size()),
                        "removedGroupCount",
                        Integer.toString(removedGroups.size()),
                        "addedDeviceCount",
                        Integer.toString(addedDevices.size()),
                        "removedDeviceCount",
                        Integer.toString(removedDevices.size())));
        return read(uid);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResultVo<CameraScopeUserVo> userOptions(String name, int page, int size) {
        access.requireSuper(access.readActor());
        CameraInputRules.pageBounds(page, size);
        String term = like(name);
        var rows = scopes.userOptions(term, (long) (page - 1) * size, size);
        var userIds = rows.stream().map(u -> u.getId()).toList();
        var adminIds = access.superAdminIds(userIds);
        var memberships = departments.forUsers(userIds);
        var items =
                rows.stream()
                        .map(
                                u ->
                                        new CameraScopeUserVo(
                                                u.getId().toString(),
                                                u.getUsername(),
                                                u.getNickname(),
                                                u.getStatus() != 2,
                                                adminIds.contains(u.getId()),
                                                memberships.getOrDefault(u.getId(), List.of())))
                        .toList();
        return new PageResultVo<>(items, page, size, scopes.userOptionCount(term));
    }

    @Transactional(readOnly = true)
    public PageResultVo<Map<String, Object>> cameraOptions(
            String groupId, boolean includeDescendants, String name, int page, int size) {
        access.requireSuper(access.readActor());
        CameraInputRules.pageBounds(page, size);
        Long gid = CameraInputRules.optionalId(groupId);
        String term = like(name);
        var tree = new CameraGroupTree(groups.allBounded());
        List<Long> groupIds =
                gid == null
                        ? null
                        : tree.all().stream().noneMatch(g -> Objects.equals(g.getId(), gid))
                                ? List.of()
                                : includeDescendants
                                        ? tree.descendants(List.of(gid))
                                        : List.of(gid);
        var rows = scopes.cameraOptions(term, groupIds, (long) (page - 1) * size, size);
        return new PageResultVo<>(
                cameraViews(rows, tree), page, size, scopes.cameraOptionCount(term, groupIds));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> reasons(String userId, String cameraId) {
        access.requireSuper(access.readActor());
        long uid = CameraInputRules.id(userId), cid = CameraInputRules.id(cameraId);
        if (users.getById(uid) == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        var c = scopes.channel(cid);
        if (c == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        var tree = new CameraGroupTree(groups.allBounded());
        var device = scopes.devices(List.of(c.getDeviceId())).getFirst();
        var ancestors = new HashSet<Long>();
        for (var placement : scopes.deviceGroups(List.of(c.getDeviceId())))
            ancestors.addAll(tree.ancestors(placement.getGroupId()));
        var grants =
                scopes.grantedGroups(uid).stream()
                        .filter(ancestors::contains)
                        .map(g -> Map.of("groupId", g.toString(), "path", tree.path(g)))
                        .toList();
        boolean direct = scopes.grantedDevices(uid).contains(c.getDeviceId());
        return Map.of(
                "cameraId",
                cameraId,
                "inScope",
                identities.isSuperAdmin(uid)
                        || (!"PENDING_ASSIGNMENT".equals(device.getLifecycle())
                                && !"PENDING_ASSIGNMENT".equals(c.getLifecycle())
                                && (direct || !grants.isEmpty())),
                "direct",
                direct,
                "groups",
                grants,
                "computedAt",
                clock.instant());
    }

    private List<Map<String, Object>> cameraViews(
            List<CameraChannelScopeRow> rows, CameraGroupTree tree) {
        var deviceIds =
                rows.stream()
                        .map(CameraChannelScopeRow::getDeviceId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
        var placements = scopes.deviceGroups(deviceIds);
        CameraInputRules.bounded(placements.size());
        Map<Long, List<String>> groupIds = new HashMap<>();
        for (var placement : placements)
            groupIds.computeIfAbsent(placement.getDeviceId(), key -> new ArrayList<>())
                    .add(placement.getGroupId().toString());
        return rows.stream()
                .map(c -> cameraView(c, tree, groupIds.getOrDefault(c.getDeviceId(), List.of())))
                .toList();
    }

    private Map<String, Object> cameraView(
            CameraChannelScopeRow c, CameraGroupTree tree, List<String> groupIds) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("deviceId", c.getDeviceId().toString());
        value.put("groupIds", groupIds);
        value.put("name", c.getName());
        String groupId = groupIds.size() == 1 ? groupIds.getFirst() : null;
        String groupPath = groupId == null ? null : tree.path(Long.valueOf(groupId));
        value.put("groupId", groupId);
        value.put("path", groupPath);
        value.put("groupPath", groupPath);
        value.put("lifecycle", c.getLifecycle());
        return value;
    }

    private static List<Long> ids(List<String> raw, int limit, String field) {
        if (raw == null || raw.size() > limit) throw CameraInputRules.invalid();
        Set<Long> result = new TreeSet<>();
        for (String s : raw)
            if (!result.add(DecimalInput.id(s, field))) throw CameraInputRules.invalid();
        return List.copyOf(result);
    }

    private static Set<Long> difference(Set<Long> a, Set<Long> b) {
        Set<Long> result = new HashSet<>(a);
        result.removeAll(b);
        return result;
    }

    private static String like(String name) {
        return com.streamfusion.platform.common.util.SqlPatterns.escapeLike(
                CameraInputRules.text(name, 128, false));
    }
}

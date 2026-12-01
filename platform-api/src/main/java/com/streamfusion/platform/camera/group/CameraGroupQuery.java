package com.streamfusion.platform.camera.group;

import static com.streamfusion.platform.camera.request.CameraInputRules.*;

import com.streamfusion.platform.camera.group.entity.CameraGroupEntity;
import com.streamfusion.platform.camera.group.mapper.CameraGroupMapper;
import com.streamfusion.platform.camera.group.vo.CameraGroupVo;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.mapper.CameraChannelScopeRow;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.common.exception.*;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Request-local bounded snapshots and scope-aware projections; never mutates group state. */
@Component
@RequiredArgsConstructor
class CameraGroupQuery {
    private final CameraGroupMapper groups;
    private final CameraScopeMapper scopes;
    private final CameraAccessService access;
    private final Clock clock;

    CameraGroupTree snapshot() {
        return new CameraGroupTree(groups.allBounded());
    }

    Map<Long, String> paths(Collection<Long> ids) {
        var tree = snapshot();
        Map<Long, String> result = new HashMap<>();
        for (Long id : ids) if (id != null) result.put(id, tree.path(id));
        return result;
    }

    List<Long> queryGroupIds(long groupId, boolean descendants) {
        return queryGroupIds(List.of(groupId), descendants);
    }

    List<Long> queryGroupIds(Collection<Long> groupIds, boolean descendants) {
        if (groupIds.isEmpty()) return List.of();
        var tree = snapshot();
        var known = new HashSet<>(tree.all().stream().map(CameraGroupEntity::getId).toList());
        return groupIds.stream()
                .filter(known::contains)
                .flatMap(id -> (descendants ? tree.descendants(List.of(id)) : List.of(id)).stream())
                .distinct()
                .toList();
    }

    PageResultVo<CameraGroupVo> page(String parentId, String name, int page, int size) {
        pageBounds(page, size);
        var actor = access.readActor();
        var tree = snapshot();
        Long parent = optionalId(parentId);
        String term = text(name, 64, false);
        var visibility = access.visibility(actor, tree);
        var deviceCounts = visibleDeviceCounts(tree, visibility);
        var visible = visibleIds(actor, tree, deviceCounts);
        List<CameraGroupEntity> rows =
                tree.all().stream()
                        .filter(g -> visible.contains(g.getId()))
                        .filter(
                                g ->
                                        term == null
                                                ? Objects.equals(parent, g.getParentId())
                                                : g.getName()
                                                        .toLowerCase(Locale.ROOT)
                                                        .contains(term.toLowerCase(Locale.ROOT)))
                        .toList();
        long offset = (long) (page - 1) * size;
        Instant observedAt = clock.instant();
        return new PageResultVo<>(
                rows.stream()
                        .skip(offset)
                        .limit(size)
                        .map(g -> vo(g, tree, visible, deviceCounts, observedAt))
                        .toList(),
                page,
                size,
                rows.size());
    }

    List<CameraGroupVo> visibleTree() {
        var actor = access.readActor();
        var tree = snapshot();
        var visibility = access.visibility(actor, tree);
        var deviceCounts = visibleDeviceCounts(tree, visibility);
        var visible = visibleIds(actor, tree, deviceCounts);
        var observedAt = clock.instant();
        return tree.all().stream()
                .filter(g -> visible.contains(g.getId()))
                .map(g -> vo(g, tree, visible, deviceCounts, observedAt))
                .toList();
    }

    CameraGroupVo get(String id) {
        var actor = access.readActor();
        access.requireSuper(actor);
        var tree = snapshot();
        return vo(
                tree.require(id(id)),
                tree,
                new HashSet<>(tree.all().stream().map(CameraGroupEntity::getId).toList()),
                visibleDeviceCounts(tree, access.visibility(actor)),
                clock.instant());
    }

    CameraChannelScopeRow requireChannel(long id) {
        var row = scopes.channel(id);
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return row;
    }

    private static Set<Long> visibleIds(
            CameraAccessService.Actor actor, CameraGroupTree tree, Map<Long, Long> counts) {
        if (!actor.superAdmin()) return counts.keySet();
        var ids = new HashSet<Long>();
        for (var group : tree.all()) ids.add(group.getId());
        return ids;
    }

    private CameraGroupVo vo(
            CameraGroupEntity row,
            CameraGroupTree tree,
            Set<Long> visible,
            Map<Long, Long> deviceCounts,
            Instant observedAt) {
        return new CameraGroupVo(
                str(row.getId()),
                strOrNull(row.getParentId()),
                row.getName(),
                row.getSortOrder(),
                row.getRemark(),
                str(row.getVersion()),
                tree.all().stream()
                        .anyMatch(
                                g ->
                                        Objects.equals(g.getParentId(), row.getId())
                                                && visible.contains(g.getId())),
                deviceCounts.getOrDefault(row.getId(), 0L),
                observedAt);
    }

    private Map<Long, Long> visibleDeviceCounts(
            CameraGroupTree tree, CameraAccessService.Visibility visibility) {
        var placements = scopes.visibleGroupDevices(visibility);
        bounded(placements.size());
        Map<Long, Set<String>> keys = new HashMap<>();
        for (var placement : placements)
            for (Long ancestor : tree.ancestors(placement.getGroupId()))
                keys.computeIfAbsent(ancestor, key -> new HashSet<>())
                        .add(placement.getDeviceKey());
        Map<Long, Long> counts = new HashMap<>();
        keys.forEach((id, devices) -> counts.put(id, (long) devices.size()));
        return counts;
    }
}

package com.streamfusion.platform.camera.group;

import static com.streamfusion.platform.camera.request.CameraInputRules.*;

import com.streamfusion.platform.camera.device.mapper.CameraDeviceGroupMapper;
import com.streamfusion.platform.camera.group.entity.CameraGroupEntity;
import com.streamfusion.platform.camera.group.vo.CameraImpactVo;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.mapper.CameraChannelScopeRow;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.common.exception.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.*;

/** Computes scope impact and binds confirmation to the caller's unchanged tree snapshot. */
@Component
@RequiredArgsConstructor
class CameraGroupChangePlanner {
    static final String CHANNEL_LIFECYCLE = "CHANNEL_LIFECYCLE";
    private final CameraScopeMapper scopes;
    private final CameraDeviceGroupMapper memberships;
    private final CameraAccessService access;
    private final CameraCryptoService crypto;
    private final Clock clock;

    String importScopeFingerprint(
            CameraAccessService.Actor actor, Long groupId, CameraGroupTree tree) {
        return crypto.sign("camera-bulk-import-scope", importScopeState(actor, groupId, tree));
    }

    boolean matchesImportScope(
            CameraAccessService.Actor actor,
            Long groupId,
            String fingerprint,
            CameraGroupTree tree) {
        return crypto.verify(
                "camera-bulk-import-scope", importScopeState(actor, groupId, tree), fingerprint);
    }

    private Object importScopeState(
            CameraAccessService.Actor actor, Long groupId, CameraGroupTree tree) {
        return List.of(actor.userId(), str(groupId), authorizationState(tree));
    }

    CameraImpactVo groupMovePreview(
            CameraAccessService.Actor actor,
            CameraGroupEntity group,
            Long target,
            CameraGroupTree tree) {
        List<Long> affected = tree.descendants(List.of(group.getId()));
        long count = scopes.visibleCount(affected, access.visibility(actor));
        return impact(
                null,
                group.getParentId(),
                target,
                "",
                tree.path(group.getParentId()),
                tree.path(target),
                count,
                null,
                groupImpact(tree, group.getId(), target),
                confirmation(
                        "GROUP_MOVE", actor, group.getId(), group.getVersion(), target, "", tree));
    }

    Map<String, Object> previewImport(
            CameraAccessService.Actor actor,
            long jobId,
            long version,
            Long groupId,
            boolean addsDevices,
            String selectionProof,
            CameraGroupTree tree) {
        if (groupId != null) tree.require(groupId);
        Set<Long> users = new HashSet<>();
        if (groupId != null && addsDevices) {
            users.addAll(scopes.usersForGroups(tree.ancestors(groupId)));
            bounded(users.size());
            users.removeAll(access.superAdminIds(users));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(
                "confirmation",
                confirmation(
                        "CAMERA_IMPORT", actor, jobId, version, groupId, selectionProof, tree));
        result.put("groupPath", groupId == null ? null : tree.path(groupId));
        result.put("affectedUserCount", users.size());
        return result;
    }

    private List<Object> authorizationState(CameraGroupTree tree) {
        var revisions = scopes.scopeVersions();
        bounded(revisions.size());
        var authorization = scopes.authorizationRevisions();
        bounded(authorization.size());
        return List.of(
                tree.all().stream()
                        .map(g -> List.of(g.getId(), str(g.getParentId()), g.getVersion()))
                        .toList(),
                revisions.stream().map(s -> List.of(s.getUserId(), s.getVersion())).toList(),
                authorization);
    }

    void validateChannelLifecycle(String current, String target, List<Long> groupIds) {
        if (groupIds.isEmpty() || !("ENABLED".equals(target) || "DISABLED".equals(target)))
            throw invalid();
        if ("PENDING_ASSIGNMENT".equals(current)) throw conflict();
    }

    CameraImpactVo cameraLifecycleImpact(
            CameraAccessService.Actor actor,
            CameraChannelScopeRow row,
            String state,
            List<Long> groupIds,
            CameraGroupTree tree) {
        validateChannelLifecycle(row.getLifecycle(), state, groupIds);
        var before = usersForCamera(row, tree, groupIds, row.getLifecycle());
        var after = usersForCamera(row, tree, groupIds, state);
        return impact(
                str(row.getId()),
                null,
                null,
                state,
                null,
                null,
                1,
                1L,
                impactCounts(before, after),
                confirmation(
                        CHANNEL_LIFECYCLE,
                        actor,
                        row.getId(),
                        row.getVersion(),
                        null,
                        cameraStateProof(state, groupIds),
                        tree));
    }

    String cameraStateProof(String state, List<Long> groups) {
        return state + "|" + groups;
    }

    private Map<String, Object> groupImpact(CameraGroupTree tree, long moved, Long target) {
        var ids = scopes.deviceIdsInGroups(tree.descendants(List.of(moved)));
        bounded(ids.size());
        var affected = scopes.devices(ids);
        var copies =
                tree.all().stream()
                        .map(
                                g -> {
                                    var c = new CameraGroupEntity();
                                    c.setId(g.getId());
                                    c.setParentId(g.getId() == moved ? target : g.getParentId());
                                    c.setName(g.getName());
                                    return c;
                                })
                        .toList();
        var afterTree = new CameraGroupTree(copies);
        Set<Long> gained = new HashSet<>(), lost = new HashSet<>();
        Map<Long, Set<Long>> groupUsers = new HashMap<>(), directUsers = new HashMap<>();
        var inherited =
                scopes.groupGrantsForImpact(
                        tree.all().stream().map(CameraGroupEntity::getId).toList());
        bounded(inherited.size());
        for (var grant : inherited) {
            groupUsers
                    .computeIfAbsent(grant.getTargetId(), x -> new HashSet<>())
                    .add(grant.getUserId());
        }
        var direct = scopes.deviceGrantsForImpact(ids);
        bounded(direct.size());
        for (var grant : direct)
            directUsers
                    .computeIfAbsent(grant.getTargetId(), x -> new HashSet<>())
                    .add(grant.getUserId());
        Map<Long, Set<Long>> deviceGroups = new HashMap<>();
        var placements = scopes.deviceGroups(ids);
        bounded(placements.size());
        for (var placement : placements) {
            deviceGroups
                    .computeIfAbsent(placement.getDeviceId(), key -> new HashSet<>())
                    .add(placement.getGroupId());
        }
        for (var device : affected) {
            if ("PENDING_ASSIGNMENT".equals(device.getLifecycle())) continue;
            var memberGroups = deviceGroups.getOrDefault(device.getDeviceId(), Set.of());
            Set<Long> before = usersFromMaps(tree, device, groupUsers, directUsers, memberGroups);
            Set<Long> after =
                    usersFromMaps(afterTree, device, groupUsers, directUsers, memberGroups);
            Set<Long> plus = new HashSet<>(after);
            plus.removeAll(before);
            gained.addAll(plus);
            Set<Long> minus = new HashSet<>(before);
            minus.removeAll(after);
            lost.addAll(minus);
        }
        Set<Long> affectedUsers = new HashSet<>(gained);
        affectedUsers.addAll(lost);
        Set<Long> admins = access.superAdminIds(affectedUsers);
        gained.removeAll(admins);
        lost.removeAll(admins);
        return Map.of(
                "gainedUserCount",
                gained.size(),
                "lostUserCount",
                lost.size(),
                "computedAt",
                clock.instant());
    }

    private static Set<Long> usersFromMaps(
            CameraGroupTree tree,
            CameraChannelScopeRow c,
            Map<Long, Set<Long>> groups,
            Map<Long, Set<Long>> direct,
            Set<Long> memberGroups) {
        Set<Long> result = new HashSet<>(direct.getOrDefault(c.getId(), Set.of()));
        for (long memberGroup : memberGroups)
            for (long gid : tree.ancestors(memberGroup))
                result.addAll(groups.getOrDefault(gid, Set.of()));
        return result;
    }

    private Set<Long> usersForCamera(
            CameraChannelScopeRow row, CameraGroupTree tree, List<Long> groupIds, String state) {
        var members = scopes.deviceMembersForImpact(row.getId());
        bounded(members.size());
        if (members.stream()
                .noneMatch(
                        member ->
                                "ENABLED"
                                        .equals(
                                                Objects.equals(member.getId(), row.getId())
                                                        ? state
                                                        : member.getLifecycle())))
            return new HashSet<>();
        return users(tree, row.getDeviceId(), groupIds);
    }

    private Set<Long> users(CameraGroupTree tree, long deviceId, List<Long> groupIds) {
        var ancestors =
                groupIds.stream().flatMap(id -> tree.ancestors(id).stream()).distinct().toList();
        var inherited = scopes.usersForGroups(ancestors);
        var direct = memberships.directUsers(deviceId);
        bounded(inherited.size());
        bounded(direct.size());
        Set<Long> ids = new HashSet<>(inherited);
        ids.addAll(direct);
        ids.removeAll(access.superAdminIds(ids));
        return ids;
    }

    private Map<String, Object> impactCounts(Set<Long> before, Set<Long> after) {
        Set<Long> gained = new HashSet<>(after);
        gained.removeAll(before);
        Set<Long> lost = new HashSet<>(before);
        lost.removeAll(after);
        return Map.of(
                "gainedUserCount",
                gained.size(),
                "lostUserCount",
                lost.size(),
                "computedAt",
                clock.instant());
    }

    String confirmation(
            String kind,
            CameraAccessService.Actor actor,
            long id,
            long version,
            Long target,
            String state,
            CameraGroupTree tree) {
        long expires = clock.instant().plusSeconds(300).getEpochSecond();
        return expires
                + "."
                + crypto.sign(
                        "camera-impact",
                        proof(kind, actor, id, version, target, state, expires, tree));
    }

    void verify(
            String kind,
            CameraAccessService.Actor actor,
            long id,
            long version,
            Long target,
            String state,
            String token,
            CameraGroupTree tree) {
        if (token == null || token.length() > 4096) throw conflict();
        int dot = token.indexOf('.');
        if (dot < 1) throw conflict();
        long expires;
        try {
            expires = Long.parseLong(token.substring(0, dot));
        } catch (NumberFormatException e) {
            throw conflict();
        }
        long now = clock.instant().getEpochSecond();
        if (expires <= now
                || expires > now + 300
                || !crypto.verify(
                        "camera-impact",
                        proof(kind, actor, id, version, target, state, expires, tree),
                        token.substring(dot + 1))) throw conflict();
    }

    private Object proof(
            String kind,
            CameraAccessService.Actor actor,
            long id,
            long version,
            Long target,
            String state,
            long expires,
            CameraGroupTree tree) {
        var attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes servlet)
                || servlet.getRequest().getSession(false) == null)
            throw BusinessException.error(ErrorCode.UNAUTHORIZED);
        var authorizationState = authorizationState(tree);
        List<CameraChannelScopeRow> affected =
                "GROUP_MOVE".equals(kind)
                        ? scopes.channelsInGroups(tree.descendants(List.of(id)))
                        : CHANNEL_LIFECYCLE.equals(kind)
                                ? scopes.deviceMembersForImpact(id)
                                : List.of();
        bounded(affected.size());
        var affectedDevices =
                "GROUP_MOVE".equals(kind)
                        ? scopes.deviceIdsInGroups(tree.descendants(List.of(id)))
                        : List.<Long>of();
        bounded(affectedDevices.size());
        var memberships = scopes.deviceGroups(affectedDevices);
        bounded(memberships.size());
        return List.of(
                kind,
                actor.userId(),
                servlet.getRequest().getSession(false).getId(),
                id,
                version,
                str(target),
                state,
                expires,
                authorizationState.get(0),
                authorizationState.get(1),
                authorizationState.get(2),
                scopes.devices(affectedDevices).stream()
                        .map(d -> List.of(d.getId(), d.getVersion(), d.getLifecycle()))
                        .toList(),
                memberships.stream().map(m -> List.of(m.getDeviceId(), m.getGroupId())).toList(),
                affected.stream()
                        .map(c -> List.of(c.getId(), c.getVersion(), c.getLifecycle()))
                        .toList());
    }

    CameraImpactVo impact(
            String cid,
            Long from,
            Long to,
            String state,
            String fromPath,
            String toPath,
            long deviceCount,
            Long channelCount,
            Map<String, Object> auth,
            String token) {
        return new CameraImpactVo(
                cid,
                strOrNull(from),
                strOrNull(to),
                state,
                fromPath,
                toPath,
                deviceCount,
                channelCount,
                auth,
                token,
                Instant.ofEpochSecond(Long.parseLong(token.substring(0, token.indexOf('.')))));
    }
}

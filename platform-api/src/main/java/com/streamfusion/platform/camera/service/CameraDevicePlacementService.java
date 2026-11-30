package com.streamfusion.platform.camera.service;

import static com.streamfusion.platform.camera.service.CameraAssetRules.requireVersionWrite;
import static com.streamfusion.platform.camera.service.CameraAssetRules.requireWrite;
import static com.streamfusion.platform.camera.service.CameraGroupRules.bounded;
import static com.streamfusion.platform.camera.service.CameraGroupRules.invalid;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.camera.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.mapper.CameraDeviceGroupMapper;
import com.streamfusion.platform.camera.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.mapper.CameraScopeMapper;
import com.streamfusion.platform.camera.pojo.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraDeviceEntity;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.common.validation.VersionCounter;
import com.streamfusion.platform.monitor.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.monitor.audit.service.AuditService;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CameraDevicePlacementService {
    private static final String CHANGE = "DEVICE_GROUPS_CHANGE";

    private final CameraAccessService access;
    private final CameraAssetRelations assets;
    private final CameraDeviceMapper devices;
    private final CameraChannelMapper channels;
    private final CameraDeviceGroupMapper memberships;
    private final CameraScopeMapper scopes;
    private final CameraGroupQuery groups;
    private final CameraGroupChangePlanner confirmations;
    private final AuditService audit;
    private final Clock clock;

    public record Command(String version, List<String> groupIds, String confirmation) {}

    public record Placement(
            String deviceId, String version, String lifecycle, List<String> groupIds) {}

    public record Preview(
            Placement current,
            List<String> groupIds,
            int affectedDeviceCount,
            int gainedUserCount,
            int lostUserCount,
            String confirmation) {}

    @Transactional(readOnly = true)
    public Placement get(String deviceId) {
        access.requireSuper(access.readActor());
        long id = DecimalInput.id(deviceId, "deviceId");
        return placement(assets.device(id, false), memberships.groupsOf(id));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Preview preview(String deviceId, Command input) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        var change = change(deviceId, input);
        var direct = memberships.directUsers(change.device().getId());
        bounded(direct.size());
        var before = users(change.before(), direct, change.tree());
        var after = users(change.after(), direct, change.tree());
        if ("PENDING_ASSIGNMENT".equals(change.device().getLifecycle())) before.clear();
        var gained = difference(after, before);
        var lost = difference(before, after);
        gained.removeAll(access.superAdminIds(gained));
        lost.removeAll(access.superAdminIds(lost));
        return new Preview(
                placement(change.device(), change.before()),
                ids(change.after()),
                change.before().equals(change.after()) ? 0 : 1,
                gained.size(),
                lost.size(),
                confirmations.confirmation(
                        CHANGE,
                        actor,
                        change.device().getId(),
                        change.device().getVersion(),
                        null,
                        change.proof(),
                        change.tree()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Placement update(String deviceId, Command input, AuditContextDto context) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        var change = change(deviceId, input);
        CameraDeviceEntity device = change.device();
        long id = device.getId();
        long version = device.getVersion();
        confirmations.verify(
                CHANGE,
                actor,
                id,
                version,
                null,
                change.proof(),
                input.confirmation(),
                change.tree());
        return apply(actor, device, change.before(), change.after(), null, context);
    }

    Placement replaceGroups(
            CameraAccessService.Actor actor,
            long id,
            List<Long> groups,
            Long skipChannelId,
            AuditContextDto context) {
        return apply(
                actor,
                assets.device(id, true),
                memberships.groupsOf(id),
                groups,
                skipChannelId,
                context);
    }

    private Placement apply(
            CameraAccessService.Actor actor,
            CameraDeviceEntity device,
            List<Long> before,
            List<Long> after,
            Long skipChannelId,
            AuditContextDto context) {
        if (before.equals(after)) return placement(device, before);
        long id = device.getId();
        long version = device.getVersion();
        long next = VersionCounter.next(version);
        for (long group : before)
            if (!after.contains(group)) requireWrite(memberships.remove(id, group));
        for (long group : after)
            if (!before.contains(group)) requireWrite(memberships.add(id, group));
        String state =
                "PENDING_ASSIGNMENT".equals(device.getLifecycle())
                        ? "ENABLED"
                        : device.getLifecycle();
        requireVersionWrite(
                devices.update(
                        null,
                        new LambdaUpdateWrapper<CameraDeviceEntity>()
                                .eq(CameraDeviceEntity::getId, id)
                                .eq(CameraDeviceEntity::getVersion, version)
                                .set(CameraDeviceEntity::getVersion, next)
                                .set(CameraDeviceEntity::getLifecycle, state)
                                .set(CameraDeviceEntity::getUpdatedAt, PlatformTime.now(clock))
                                .set(CameraDeviceEntity::getUpdatedBy, actor.userId())));
        var now = PlatformTime.now(clock);
        channels.update(
                null,
                new LambdaUpdateWrapper<CameraChannelEntity>()
                        .eq(CameraChannelEntity::getDeviceId, id)
                        .ne(skipChannelId != null, CameraChannelEntity::getId, skipChannelId)
                        .eq(CameraChannelEntity::getLifecycle, "PENDING_ASSIGNMENT")
                        .set(CameraChannelEntity::getLifecycle, "ENABLED")
                        .setIncrBy(CameraChannelEntity::getVersion, 1)
                        .set(CameraChannelEntity::getUpdatedAt, now)
                        .set(CameraChannelEntity::getUpdatedBy, actor.userId()));
        audit.record(
                actor.userId(),
                "CAMERA_DEVICE",
                id,
                CHANGE,
                "SUCCESS",
                null,
                context,
                Map.of(
                        "beforeGroupIds",
                        ids(before),
                        "afterGroupIds",
                        ids(after),
                        "beforeVersion",
                        Long.toString(version),
                        "afterVersion",
                        Long.toString(next)));
        device.setVersion(next);
        device.setLifecycle(state);
        return placement(device, after);
    }

    private Change change(String deviceId, Command input) {
        if (input == null
                || input.groupIds() == null
                || input.groupIds().isEmpty()
                || input.groupIds().size() > 200) throw invalid();
        long id = DecimalInput.id(deviceId, "deviceId");
        var device = assets.device(id, true);
        CameraAssetRules.requireVersion(
                device.getVersion(), DecimalInput.version(input.version(), "version"), false);
        var tree = groups.snapshot();
        var target =
                input.groupIds().stream()
                        .map(value -> DecimalInput.id(value, "groupIds"))
                        .distinct()
                        .sorted()
                        .toList();
        target.forEach(tree::require);
        return new Change(device, memberships.groupsOf(id), target, tree);
    }

    private Set<Long> users(List<Long> groupIds, List<Long> direct, CameraGroupTree tree) {
        List<Long> ancestors =
                groupIds.stream().flatMap(id -> tree.ancestors(id).stream()).distinct().toList();
        var inherited = scopes.usersForGroups(ancestors);
        bounded(inherited.size());
        var users = new HashSet<>(direct);
        users.addAll(inherited);
        return users;
    }

    private static Set<Long> difference(Set<Long> left, Set<Long> right) {
        var result = new HashSet<>(left);
        result.removeAll(right);
        return result;
    }

    private static Placement placement(CameraDeviceEntity row, List<Long> groups) {
        return new Placement(
                row.getId().toString(),
                row.getVersion().toString(),
                row.getLifecycle(),
                ids(groups));
    }

    private static List<String> ids(List<Long> ids) {
        return ids.stream().map(Object::toString).toList();
    }

    private record Change(
            CameraDeviceEntity device, List<Long> before, List<Long> after, CameraGroupTree tree) {
        String proof() {
            return device.getLifecycle() + "|" + before + "|" + after;
        }
    }
}

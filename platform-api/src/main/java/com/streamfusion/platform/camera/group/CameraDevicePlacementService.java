package com.streamfusion.platform.camera.group;

import static com.streamfusion.platform.camera.device.service.CameraAssetRules.requireVersionWrite;
import static com.streamfusion.platform.camera.device.service.CameraAssetRules.requireWrite;
import static com.streamfusion.platform.camera.request.CameraInputRules.bounded;
import static com.streamfusion.platform.camera.request.CameraInputRules.invalid;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraDeviceEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceGroupMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.device.service.CameraAssetRelations;
import com.streamfusion.platform.camera.device.service.CameraAssetRules;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.common.validation.VersionCounter;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    private final CameraGroupHistory history;
    private final CameraScopeMapper scopes;
    private final CameraGroupQuery groups;
    private final CameraGroupChangePlanner confirmations;
    private final AuditService audit;
    private final Clock clock;

    public record Command(
            String version, String groupId, List<String> groupIds, String confirmation) {
        long target() {
            if (groupIds != null && (groupId != null || groupIds.size() != 1)) throw invalid();
            return DecimalInput.id(groupIds == null ? groupId : groupIds.getFirst(), "groupId");
        }
    }

    public record Placement(String deviceId, String version, String lifecycle, String groupId) {
        @JsonProperty("groupIds")
        public List<String> groupIds() {
            return groupId == null ? List.of() : List.of(groupId);
        }
    }

    public record Preview(
            Placement current,
            String groupId,
            int affectedDeviceCount,
            int gainedUserCount,
            int lostUserCount,
            String confirmation) {
        @JsonProperty("groupIds")
        public List<String> groupIds() {
            return List.of(groupId);
        }
    }

    @Transactional(readOnly = true)
    public Placement get(String deviceId) {
        access.requireSuper(access.readActor());
        long id = DecimalInput.id(deviceId, "deviceId");
        return placement(assets.device(id, false), memberships.groupOf(id));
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
                change.after().toString(),
                Objects.equals(change.before(), change.after()) ? 0 : 1,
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
        return apply(actor, device, change.before(), change.after(), context);
    }

    private Placement apply(
            CameraAccessService.Actor actor,
            CameraDeviceEntity device,
            Long before,
            Long after,
            AuditContextDto context) {
        if (after.equals(before)) return placement(device, before);
        long id = device.getId();
        long version = device.getVersion();
        long next = VersionCounter.next(version);
        if (before != null) requireWrite(memberships.remove(id, before));
        requireWrite(memberships.add(id, after));
        history.placeDevice(id, after);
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
                        before == null ? List.of() : List.of(before.toString()),
                        "afterGroupIds",
                        List.of(after.toString()),
                        "beforeVersion",
                        Long.toString(version),
                        "afterVersion",
                        Long.toString(next)));
        device.setVersion(next);
        device.setLifecycle(state);
        return placement(device, after);
    }

    private Change change(String deviceId, Command input) {
        if (input == null) throw invalid();
        long id = DecimalInput.id(deviceId, "deviceId");
        var device = assets.device(id, true);
        CameraAssetRules.requireVersion(
                device.getVersion(), DecimalInput.version(input.version(), "version"), false);
        var tree = groups.snapshot();
        long group = input.target();
        tree.require(group);
        return new Change(device, memberships.groupOf(id), group, tree);
    }

    private Set<Long> users(Long group, List<Long> direct, CameraGroupTree tree) {
        List<Long> ancestors = tree.ancestors(group);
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

    private static Placement placement(CameraDeviceEntity row, Long group) {
        return new Placement(
                row.getId().toString(),
                row.getVersion().toString(),
                row.getLifecycle(),
                group == null ? null : group.toString());
    }

    private record Change(
            CameraDeviceEntity device, Long before, Long after, CameraGroupTree tree) {
        String proof() {
            return device.getLifecycle() + "|" + before + "|" + after;
        }
    }
}

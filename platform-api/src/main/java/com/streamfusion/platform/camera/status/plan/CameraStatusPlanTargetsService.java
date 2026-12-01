package com.streamfusion.platform.camera.status.plan;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceGroupRow;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.device.vo.CameraAddressVo;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.CameraSourceQueries;
import com.streamfusion.platform.camera.status.probe.CameraRtspTargetService;
import com.streamfusion.platform.camera.status.query.CameraDeviceStatusVo;
import com.streamfusion.platform.camera.status.query.CameraStatusPageRow;
import com.streamfusion.platform.camera.status.query.CameraStatusQueryService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.common.validation.DecimalInput;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Configuration preview only. Creation and execution still recheck authorization and targets. */
@Service
@RequiredArgsConstructor
public class CameraStatusPlanTargetsService {
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraScopeMapper scopes;
    private final CameraStatusPlanMapper plans;
    private final CameraStatusPlanTargetMapper targets;
    private final CameraAccessService access;
    private final CameraCryptoService crypto;
    private final CameraRtspTargetService rtsp;
    private final CameraStatusQueryService status;
    private final CameraSourceQueries sources;
    private final com.streamfusion.platform.camera.group.CameraGroupService groups;

    public record Query(
            @Schema(description = "核对范围：ALL为当前授权全量，GROUPS为视频分组，PAGE为指定设备，PLAN为已有任务") String scope,
            @Schema(description = "指定的本地设备ID，仅PAGE范围填写") List<String> deviceIds,
            @Schema(description = "已有任务编号，仅PLAN范围填写") String planId,
            @Schema(description = "视频分组ID，仅GROUPS范围填写，包含子分组") List<String> groupIds,
            @Schema(description = "按设备覆盖默认检测通道和码流")
                    List<CameraStatusPlanCommand.Selection> targetSelections) {
        @JsonAnySetter
        void rejectUnknown(String field, Object value) {
            throw invalid();
        }
    }

    public record Target(
            @Schema(description = "本地设备ID") String deviceId,
            @Schema(description = "目标名称") String name,
            @Schema(description = "不可检测的原因码，可检测时为空") String reasonCode,
            @Schema(description = "设备所有已归档成员的分组ID，不依赖树展开") List<String> groupIds,
            @Schema(description = "实际选中的检测通道ID") String channelId,
            @Schema(description = "检测通道名称") String channelName,
            @Schema(description = "实际选中的码流ID") String streamProfileId,
            @Schema(description = "检测码流名称") String profileName,
            @Schema(description = "是否支持直连视频检测；平台目标为false") boolean videoSupported) {}

    public record Preview(
            @Schema(description = "范围内各目标的配置核对结果") List<Target> targets,
            @Schema(description = "范围是否超过单个任务2000个目标的上限") boolean limitExceeded,
            @Schema(description = "当前授权范围全部启用设备数，用于树根节点全选状态") long totalCount) {}

    @Transactional(readOnly = true)
    public Preview preview(Query query) {
        if (query == null || query.scope() == null) throw invalid();
        var overrides = selections(query.targetSelections());
        var actor = access.readActor();
        var visibility = access.visibility(actor);
        long totalCount = scopes.visibleDeviceCount(visibility, true);
        List<Long> deviceIds;
        List<Long> selectedGroups = null;
        List<CameraStatusPlanTargetEntity> fixedTargets = List.of();
        if (!"GROUPS".equals(query.scope()) && query.groupIds() != null) throw invalid();
        switch (query.scope()) {
            case "GROUPS" -> {
                if (query.deviceIds() != null
                        || query.planId() != null
                        || query.groupIds() == null
                        || query.groupIds().isEmpty()
                        || query.groupIds().size() > 100) throw invalid();
                selectedGroups =
                        groups.queryGroupIds(
                                query.groupIds().stream()
                                        .map(id -> DecimalInput.id(id, "groupId"))
                                        .toList(),
                                true);
                if (selectedGroups.isEmpty()) return new Preview(List.of(), false, totalCount);
                deviceIds = null;
            }
            case "ALL" -> {
                if (query.deviceIds() != null || query.planId() != null) throw invalid();
                deviceIds = null;
            }
            case "PAGE" -> {
                if (query.planId() != null
                        || query.deviceIds() == null
                        || query.deviceIds().size() > 2000) throw invalid();
                deviceIds = parseDeviceIds(query.deviceIds());
            }
            case "PLAN" -> {
                if (query.deviceIds() != null) throw invalid();
                var plan = plans.selectById(DecimalInput.id(query.planId(), "planId"));
                if (plan == null || plan.getActorUserId() != actor.userId())
                    throw BusinessException.error(ErrorCode.NOT_FOUND);
                fixedTargets = targets.forPlan(plan.getId());
                deviceIds =
                        fixedTargets.stream()
                                .map(CameraStatusPlanTargetEntity::getDeviceId)
                                .toList();
                if (deviceIds.size() != plan.getTargetCount())
                    throw BusinessException.error(ErrorCode.CONFLICT);
            }
            default -> throw invalid();
        }
        if (deviceIds != null && deviceIds.isEmpty()) {
            if (!overrides.isEmpty()) throw invalid();
            return new Preview(List.of(), false, totalCount);
        }
        var rows = candidates(deviceIds, selectedGroups, fixedTargets, visibility);
        // Never silently present a truncated all-device scope as a complete patrol.
        if (rows.size() > 2000) return new Preview(List.of(), true, totalCount);
        var resolved = resolve(rows, fixedTargets, overrides, visibility);
        rows = resolved.rows();
        var chosen = resolved.profiles();
        var byChannel =
                chosen.stream()
                        .collect(
                                Collectors.toMap(
                                        profile -> profile.getChannelId(), Function.identity()));
        var inspections = rtsp.inspectBatch(rows, chosen, crypto.activeKeyId(), Map.of()).current();
        var result = new ArrayList<Target>();
        var groupIds =
                groupMemberships(rows.stream().map(CameraChannelEntity::getDeviceId).toList());
        var platformProfiles =
                chosen.isEmpty()
                        ? java.util.Set.<Long>of()
                        : rtsp.platformProfiles(
                                chosen.stream().map(CameraProfileEntity::getId).toList());
        for (var row : rows) {
            String id = row.getDeviceId().toString();
            var profile = byChannel.get(row.getId());
            var inspection = profile == null ? null : inspections.get(profile.getId());
            String reason =
                    profile == null
                            ? "PROFILE_NOT_CONFIGURED"
                            : inspection == null
                                    ? "CONFIGURATION_UNAVAILABLE"
                                    : inspection.blockingReasonCode();
            result.add(
                    new Target(
                            id,
                            row.getDeviceName() == null ? row.getName() : row.getDeviceName(),
                            reason,
                            groupIds.getOrDefault(row.getDeviceId(), List.of()),
                            row.getId().toString(),
                            row.getName(),
                            profile == null ? null : profile.getId().toString(),
                            profile == null ? null : profile.getLabel(),
                            profile == null || !platformProfiles.contains(profile.getId())));
        }
        if (deviceIds != null) {
            var present = result.stream().map(Target::deviceId).collect(Collectors.toSet());
            for (Long deviceId : deviceIds)
                if (!present.contains(deviceId.toString()))
                    result.add(
                            new Target(
                                    deviceId.toString(),
                                    deviceId.toString(),
                                    "TARGET_UNAVAILABLE",
                                    List.of(),
                                    null,
                                    null,
                                    null,
                                    null,
                                    false));
        }
        return new Preview(List.copyOf(result), false, totalCount);
    }

    private static BusinessException invalid() {
        return BusinessException.error(ErrorCode.VALIDATION_ERROR);
    }

    static List<CameraStatusPlanCommand.Selection> selections(
            List<CameraStatusPlanCommand.Selection> input) {
        if (input == null) return List.of();
        if (input.size() > 2000) throw invalid();
        var keys = new HashSet<String>();
        for (var item : input) {
            if (item == null || !keys.add(item.deviceId())) throw invalid();
            DecimalInput.id(item.deviceId(), "deviceId");
            DecimalInput.id(item.channelId(), "channelId");
            DecimalInput.id(item.streamProfileId(), "streamProfileId");
        }
        return input.stream()
                .sorted(Comparator.comparing(CameraStatusPlanCommand.Selection::deviceId))
                .toList();
    }

    record Resolved(List<CameraStatusPageRow> rows, List<CameraProfileEntity> profiles) {}

    /**
     * Shared by preview and creation. All replacements must stay in the authorized device range.
     */
    Resolved resolve(
            List<CameraStatusPageRow> defaults,
            List<CameraStatusPlanTargetEntity> fixed,
            List<CameraStatusPlanCommand.Selection> selections,
            CameraAccessService.Visibility visibility) {
        var rows = new java.util.LinkedHashMap<Long, CameraStatusPageRow>();
        for (var row : defaults) rows.put(row.getDeviceId(), row);
        var explicitProfiles = new HashMap<Long, Long>();
        for (var target : fixed) explicitProfiles.put(target.getChannelId(), target.getProfileId());
        if (!selections.isEmpty()) {
            var requested =
                    channels
                            .statusSelectedChannels(
                                    selections.stream()
                                            .map(s -> DecimalInput.id(s.channelId(), "channelId"))
                                            .distinct()
                                            .toList(),
                                    visibility)
                            .stream()
                            .collect(
                                    Collectors.toMap(
                                            CameraChannelEntity::getId, Function.identity()));
            for (var selection : selections) {
                var row = requested.get(DecimalInput.id(selection.channelId(), "channelId"));
                long deviceId = DecimalInput.id(selection.deviceId(), "deviceId");
                if (!rows.containsKey(deviceId) || row == null || row.getDeviceId() != deviceId)
                    throw BusinessException.error(ErrorCode.NOT_FOUND)
                            .diagnosed("PLAN_TARGET_UNAVAILABLE");
                var original = rows.get(deviceId);
                row.setDeviceName(original.getDeviceName());
                rows.put(deviceId, row);
                explicitProfiles.put(
                        row.getId(),
                        DecimalInput.id(selection.streamProfileId(), "streamProfileId"));
            }
        }
        if (rows.isEmpty()) return new Resolved(List.of(), List.of());
        var automatic =
                profiles
                        .statusRepresentatives(
                                rows.values().stream().map(CameraChannelEntity::getId).toList())
                        .stream()
                        .collect(
                                Collectors.toMap(
                                        CameraProfileEntity::getChannelId, Function.identity()));
        var explicit =
                explicitProfiles.isEmpty()
                        ? Map.<Long, CameraProfileEntity>of()
                        : profiles.selectByIds(explicitProfiles.values()).stream()
                                .collect(
                                        Collectors.toMap(
                                                CameraProfileEntity::getId, Function.identity()));
        var chosen = new ArrayList<CameraProfileEntity>();
        for (var row : rows.values()) {
            if (explicitProfiles.containsKey(row.getId())) {
                var profile = explicit.get(explicitProfiles.get(row.getId()));
                if (profile == null
                        || !Boolean.TRUE.equals(profile.getEnabled())
                        || !profile.getChannelId().equals(row.getId()))
                    throw BusinessException.error(ErrorCode.CONFLICT)
                            .diagnosed("PLAN_PROFILE_MISSING");
                chosen.add(profile);
            } else if (automatic.containsKey(row.getId())) chosen.add(automatic.get(row.getId()));
        }
        return new Resolved(List.copyOf(rows.values()), List.copyOf(chosen));
    }

    static List<Long> parseDeviceIds(List<String> input) {
        return input.stream()
                .map(value -> DecimalInput.id(value, "deviceId"))
                .distinct()
                .sorted()
                .toList();
    }

    List<CameraStatusPageRow> candidates(
            List<Long> deviceIds,
            List<Long> groupIds,
            List<CameraStatusPlanTargetEntity> fixed,
            CameraAccessService.Visibility visibility) {
        if (deviceIds != null && deviceIds.isEmpty() || groupIds != null && groupIds.isEmpty())
            return List.of();
        if (fixed.isEmpty())
            return channels.statusRepresentatives(deviceIds, groupIds, visibility, 2001);
        var owners =
                fixed.stream()
                        .collect(
                                Collectors.toMap(
                                        CameraStatusPlanTargetEntity::getChannelId,
                                        CameraStatusPlanTargetEntity::getDeviceId));
        return channels.statusSelectedChannels(List.copyOf(owners.keySet()), visibility).stream()
                .filter(row -> row.getDeviceId().equals(owners.get(row.getId())))
                .toList();
    }

    public record DeviceOption(
            @Schema(description = "本地设备ID") String deviceId,
            @Schema(description = "设备显示名称") String name,
            @Schema(description = "设备所属视频组ID") List<String> groupIds,
            @Schema(description = "设备的接入地址") CameraAddressVo accessAddress,
            @Schema(description = "设备最近的检测摘要") CameraDeviceStatusVo statusSummary) {}

    @Transactional(readOnly = true)
    public PageResultVo<DeviceOption> devices(int page, int size, String name, String groupId) {
        if (page < 1 || page > 100000 || size < 1 || size > 100) throw invalid();
        String term = name == null || name.isBlank() ? null : name.strip();
        if (term != null && term.codePointCount(0, term.length()) > 128) throw invalid();
        var groupIds =
                groupId == null
                        ? null
                        : groups.queryGroupIds(DecimalInput.id(groupId, "groupId"), false);
        if (groupIds != null && groupIds.isEmpty())
            return new PageResultVo<>(List.of(), page, size, 0);
        var visibility = access.visibility(access.readActor());
        var result =
                channels.patrolDevicePage(
                        new Page<>(page, size), groupIds, SqlPatterns.escapeLike(term), visibility);
        var addresses =
                sources.displayAddresses(
                        result.getRecords().stream()
                                .map(CameraDeviceGroupRow::getSourceId)
                                .filter(java.util.Objects::nonNull)
                                .distinct()
                                .toList());
        var summaries = status.deviceSummaries(result.getRecords(), visibility);
        var memberships =
                groupMemberships(
                        result.getRecords().stream()
                                .map(CameraDeviceGroupRow::getDeviceId)
                                .toList());
        return PageResultVo.from(
                result,
                result.getRecords().stream()
                        .map(
                                row ->
                                        new DeviceOption(
                                                row.getDeviceId().toString(),
                                                row.getName(),
                                                memberships.getOrDefault(
                                                        row.getDeviceId(), List.of()),
                                                row.getSourceId() == null
                                                        ? null
                                                        : addresses.get(row.getSourceId()),
                                                summaries.get(row.getDeviceId())))
                        .toList());
    }

    private Map<Long, List<String>> groupMemberships(List<Long> deviceIds) {
        if (deviceIds.isEmpty()) return Map.of();
        var placements = scopes.deviceGroups(deviceIds);
        if (placements.size() > 10000) throw BusinessException.error(ErrorCode.CONFLICT);
        Map<Long, List<String>> result = new HashMap<>();
        for (var placement : placements)
            result.computeIfAbsent(placement.getDeviceId(), id -> new ArrayList<>())
                    .add(placement.getGroupId().toString());
        return result;
    }
}

package com.streamfusion.platform.camera.status.plan;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.driver.spi.PlatformStatusAdapter;
import com.streamfusion.platform.camera.group.CameraGroupService;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.camera.request.CameraRequestKey;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.status.CameraStatusLayer;
import com.streamfusion.platform.camera.status.CameraStatusProperties;
import com.streamfusion.platform.camera.status.execution.CameraStatusService;
import com.streamfusion.platform.camera.status.probe.CameraRtspTargetService;
import com.streamfusion.platform.camera.status.query.CameraStatusPageRow;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

/** Fixed targets and finite slots. Dispatch is small and never replays missed slots. */
@Service
public class CameraStatusPlanService {
    private final CameraStatusPlanMapper plans;
    private final CameraStatusPlanTargetMapper targets;
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraAccessService access;
    private final CameraCryptoService crypto;
    private final CameraRtspTargetService rtsp;
    private final CameraStatusService status;
    private final CameraStatusProperties properties;
    private final Clock clock;
    private final AuditService audit;
    private final CameraGroupService groups;
    private final CameraStatusPlanTargetsService targetSelection;
    private final CameraStatusPlanScheduler scheduler;

    private record ValidatedCommand(
            String name,
            long reusedPlanId,
            List<Long> groupIds,
            List<Long> deviceIds,
            Instant requested,
            List<CameraStatusPlanCommand.Selection> selections) {}

    @Autowired
    public CameraStatusPlanService(
            CameraStatusPlanMapper plans,
            CameraStatusPlanTargetMapper targets,
            CameraChannelMapper channels,
            CameraProfileMapper profiles,
            CameraAccessService access,
            CameraCryptoService crypto,
            CameraRtspTargetService rtsp,
            CameraStatusService status,
            CameraStatusProperties properties,
            Clock clock,
            AuditService audit,
            CameraGroupService groups,
            CameraStatusPlanTargetsService targetSelection,
            CameraStatusPlanScheduler scheduler) {
        this.plans = plans;
        this.targets = targets;
        this.channels = channels;
        this.profiles = profiles;
        this.access = access;
        this.crypto = crypto;
        this.rtsp = rtsp;
        this.status = status;
        this.properties = properties;
        this.clock = clock;
        this.audit = audit;
        this.groups = groups;
        this.targetSelection = targetSelection;
        this.scheduler = scheduler;
    }

    CameraStatusPlanService(
            CameraStatusPlanMapper plans,
            CameraStatusPlanTargetMapper targets,
            CameraChannelMapper channels,
            CameraProfileMapper profiles,
            CameraAccessService access,
            AccessWriteLock coordination,
            CameraCryptoService crypto,
            CameraRtspTargetService rtsp,
            CameraStatusService status,
            CameraStatusProperties properties,
            PlatformTransactionManager manager,
            Clock clock,
            AuditService audit,
            CameraGroupService groups,
            CameraStatusPlanTargetsService targetSelection) {
        this(
                plans,
                targets,
                channels,
                profiles,
                access,
                crypto,
                rtsp,
                status,
                properties,
                clock,
                audit,
                groups,
                targetSelection,
                new CameraStatusPlanScheduler(
                        plans,
                        targets,
                        profiles,
                        rtsp,
                        coordination,
                        status,
                        properties,
                        manager,
                        clock));
    }

    @Transactional
    public CameraStatusPlanVo create(CameraStatusPlanCommand command, AuditContextDto context) {
        var validated = validateCommand(command);
        var actor = access.lockActor();
        var input = requestFingerprintPayload(command, validated);
        var prior = plans.byRequest(actor.userId(), command.clientRequestId());
        if (prior != null) {
            if (!MessageDigest.isEqual(
                    prior.getRequestFingerprint(),
                    crypto.digest(prior.getRequestKeyId(), "camera-status-plan-request", input)))
                throw error(ErrorCode.CONFLICT).diagnosed("PLAN_REQUEST_REUSED");
            return view(prior);
        }
        CameraRequestKey.requireFresh(validated.requested(), clock.instant());
        List<CameraStatusPlanTargetEntity> fixedTargets = List.of();
        if (validated.reusedPlanId() != 0) {
            var reused = plans.selectById(validated.reusedPlanId());
            if (reused == null || reused.getActorUserId() != actor.userId())
                throw error(ErrorCode.NOT_FOUND);
            fixedTargets = targets.forPlan(validated.reusedPlanId());
            if (fixedTargets.size() != reused.getTargetCount())
                throw error(ErrorCode.CONFLICT).diagnosed("PLAN_TARGET_UNAVAILABLE");
        }
        requireActivePlanQuota(actor.userId());
        var visibility = access.visibility(actor);
        var candidateRows = resolveCandidateRows(validated, fixedTargets, visibility);
        var resolved =
                targetSelection.resolve(
                        candidateRows, fixedTargets, validated.selections(), visibility);
        var rows = resolved.rows();
        var chosen = resolved.profiles();
        var owners =
                rows.stream()
                        .collect(
                                Collectors.toMap(
                                        CameraChannelEntity::getId,
                                        CameraChannelEntity::getDeviceId));
        if (chosen.size() != rows.size())
            throw error(ErrorCode.CONFLICT).diagnosed("PLAN_PROFILE_MISSING");
        String keyId = crypto.activeKeyId();
        var prepared = rtsp.prepareBatch(rows, chosen);
        boolean includesMedia =
                command.effectiveLayer() == CameraStatusLayer.MEDIA || command.includesVideo();
        requireMediaForStreamTargets(includesMedia, prepared.streamProfiles());
        int mediaTargetCount =
                includesMedia ? chosen.size() - prepared.platformProfiles().size() : 0;
        int videoAfterControl =
                command.includesVideo() ? mediaTargetCount - prepared.streamProfiles().size() : 0;
        var inspections = prepared.inspect(chosen, keyId, Map.of()).current();
        if (chosen.stream()
                .anyMatch(
                        p ->
                                inspections.get(p.getId()) == null
                                        || inspections.get(p.getId()).blockingReasonCode() != null))
            throw error(ErrorCode.CONFLICT).diagnosed("PLAN_TARGET_NOT_CHECKABLE");
        var batches = batches(chosen, prepared.platformProfiles());
        requireDispatchCapacity(
                batches.size(),
                mediaTargetCount,
                command.intervalMinutes(),
                videoAfterControl,
                "MEDIA_PLAN_CAPACITY_EXCEEDED");
        var plan =
                insertPlan(
                        actor,
                        command,
                        validated.name(),
                        keyId,
                        input,
                        chosen.size(),
                        mediaTargetCount);
        long intervalMs = command.intervalMinutes() * 60_000L;
        for (int index = 0; index < batches.size(); index++) {
            for (var profile : batches.get(index)) {
                var target = new CameraStatusPlanTargetEntity();
                target.setId(DefaultIdentifierGenerator.getInstance().nextId(target).longValue());
                target.setPlanId(plan.getId());
                target.setChannelId(profile.getChannelId());
                target.setDeviceId(owners.get(profile.getChannelId()));
                target.setProfileId(profile.getId());
                target.setConnectionKeyId(keyId);
                target.setConnectionDigest(inspections.get(profile.getId()).connectionDigest());
                target.setNextAt(
                        plan.getStartAt()
                                .plusNanos(index * intervalMs / batches.size() * 1_000_000));
                target.setBlocked(false);
                targets.insert(target);
            }
        }
        audit.record(
                actor.userId(),
                "CAMERA_STATUS_PLAN",
                plan.getId(),
                "CAMERA_STATUS_PLAN_CREATE",
                "SUCCESS",
                null,
                context,
                Map.of(
                        "name",
                        planAuditName(plan),
                        "targetCount",
                        Integer.toString(plan.getTargetCount()),
                        "intervalMinutes",
                        Integer.toString(command.intervalMinutes()),
                        "durationHours",
                        Integer.toString(command.durationHours()),
                        "afterState",
                        "ACTIVE"));
        return view(plan);
    }

    private ValidatedCommand validateCommand(CameraStatusPlanCommand command) {
        if (command == null
                || command.deviceIds() == null
                || command.deviceIds().isEmpty()
                || command.deviceIds().size() > 2000
                || command.intervalMinutes() == null
                || command.intervalMinutes() < 5
                || command.intervalMinutes() > 1440
                || command.durationHours() == null
                || command.durationHours() < 1
                || command.durationHours() > 168
                || command.durationHours() * 60 < command.intervalMinutes()
                || !List.of("POLLING", "PARALLEL").contains(command.effectiveMode())
                || command.effectiveParallelism() < 1
                || command.effectiveParallelism() > 4
                || "POLLING".equals(command.effectiveMode()) && command.effectiveParallelism() != 1
                || (command.effectiveLayer() == CameraStatusLayer.MEDIA || command.includesVideo())
                        && command.effectiveParallelism() != 1)
            throw error(ErrorCode.VALIDATION_ERROR);
        if (command.effectiveLayer() == CameraStatusLayer.UPSTREAM)
            throw error(ErrorCode.VALIDATION_ERROR);
        if (command.includesVideo() && command.effectiveLayer() != CameraStatusLayer.CONTROL)
            throw error(ErrorCode.VALIDATION_ERROR);
        if (command.groupIds() != null
                && (command.groupIds().isEmpty() || command.groupIds().size() > 100))
            throw error(ErrorCode.VALIDATION_ERROR);
        if (command.planId() != null && command.groupIds() != null)
            throw error(ErrorCode.VALIDATION_ERROR);
        String name = null;
        if (command.name() != null) {
            name = command.name().strip();
            if (name.isEmpty()
                    || name.codePointCount(0, name.length()) > 80
                    || name.codePoints().anyMatch(Character::isISOControl))
                throw error(ErrorCode.VALIDATION_ERROR);
        }
        long reusedPlanId =
                command.planId() == null ? 0L : DecimalInput.id(command.planId(), "planId");
        var groupIds =
                command.groupIds() == null
                        ? List.<Long>of()
                        : command.groupIds().stream()
                                .map(id -> DecimalInput.id(id, "groupId"))
                                .distinct()
                                .sorted()
                                .toList();
        var deviceIds = CameraStatusPlanTargetsService.parseDeviceIds(command.deviceIds());
        var requested = CameraRequestKey.timestamp(command.clientRequestId());
        var selections = CameraStatusPlanTargetsService.selections(command.targetSelections());
        if (selections.stream()
                .anyMatch(s -> !deviceIds.contains(DecimalInput.id(s.deviceId(), "deviceId"))))
            throw error(ErrorCode.VALIDATION_ERROR);
        return new ValidatedCommand(name, reusedPlanId, groupIds, deviceIds, requested, selections);
    }

    private static Map<String, Object> requestFingerprintPayload(
            CameraStatusPlanCommand command, ValidatedCommand validated) {
        Map<String, Object> input =
                Map.of(
                        "deviceIds",
                        validated.deviceIds(),
                        "interval",
                        command.intervalMinutes(),
                        "hours",
                        command.durationHours(),
                        "layer",
                        command.effectiveLayer().name(),
                        "dispatchMode",
                        command.effectiveMode(),
                        "parallelism",
                        command.effectiveParallelism(),
                        "groupIds",
                        validated.groupIds(),
                        "planId",
                        validated.reusedPlanId());
        // Keep the legacy fingerprint unchanged when the new optional switch is off.
        if (command.includesVideo()) {
            input = new LinkedHashMap<>(input);
            input.put("checkVideo", true);
        }
        if (!validated.selections().isEmpty()) {
            input = new LinkedHashMap<>(input);
            input.put("targetSelections", validated.selections());
        }
        if (validated.name() != null) {
            input = new LinkedHashMap<>(input);
            input.put("name", validated.name());
        }
        return input;
    }

    private List<CameraStatusPageRow> resolveCandidateRows(
            ValidatedCommand validated,
            List<CameraStatusPlanTargetEntity> fixed,
            CameraAccessService.Visibility visibility) {
        var selectedGroups =
                validated.groupIds().isEmpty()
                        ? null
                        : groups.queryGroupIds(validated.groupIds(), true);
        var candidates =
                targetSelection.candidates(
                        validated.deviceIds(), selectedGroups, fixed, visibility);
        var requested = new HashSet<>(validated.deviceIds());
        var rows =
                candidates.stream().filter(row -> requested.contains(row.getDeviceId())).toList();
        if (rows.isEmpty() || rows.size() > 2000)
            throw error(ErrorCode.CONFLICT).diagnosed("PLAN_TARGET_RANGE_INVALID");
        var present =
                rows.stream().map(CameraChannelEntity::getDeviceId).distinct().sorted().toList();
        if (!present.equals(validated.deviceIds()))
            throw error(ErrorCode.NOT_FOUND).diagnosed("PLAN_TARGET_UNAVAILABLE");
        return rows;
    }

    private CameraStatusPlanEntity insertPlan(
            Actor actor,
            CameraStatusPlanCommand command,
            String name,
            String keyId,
            Map<String, Object> input,
            int targetCount,
            int mediaTargetCount) {
        var plan = new CameraStatusPlanEntity();
        plan.setId(DefaultIdentifierGenerator.getInstance().nextId(plan).longValue());
        plan.setActorUserId(actor.userId());
        plan.setName(name);
        plan.setClientRequestId(command.clientRequestId());
        plan.setRequestKeyId(keyId);
        plan.setRequestFingerprint(crypto.digest(keyId, "camera-status-plan-request", input));
        plan.setState("ACTIVE");
        plan.setLayer(command.effectiveLayer().name());
        plan.setCheckVideo(command.includesVideo());
        plan.setDispatchMode(command.effectiveMode());
        plan.setParallelism(command.effectiveParallelism());
        plan.setMediaTargetCount(mediaTargetCount);
        plan.setIntervalMinutes(command.intervalMinutes());
        plan.setTargetCount(targetCount);
        plan.setStartAt(now().plusSeconds(1));
        plan.setEndAt(plan.getStartAt().plusHours(command.durationHours()));
        plan.setCreatedAt(now());
        plan.setUpdatedAt(now());
        plan.setVersion(0L);
        plans.insert(plan);
        return plan;
    }

    @Transactional(readOnly = true)
    public List<CameraStatusPlanVo> list() {
        var actor = access.readActor();
        return plans.forActor(actor.userId()).stream().map(this::view).toList();
    }

    @Transactional
    public CameraStatusPlanVo stop(String id, String version, AuditContextDto context) {
        var actor = access.lockActor();
        var plan = lockOwnedPlan(id, version, actor.userId());
        if ("ACTIVE".equals(plan.getState())) {
            plan.setState("STOPPED");
            plan.setVersion(plan.getVersion() + 1);
            plan.setUpdatedAt(now());
            plans.updateById(plan);
            audit.record(
                    actor.userId(),
                    "CAMERA_STATUS_PLAN",
                    plan.getId(),
                    "CAMERA_STATUS_PLAN_STOP",
                    "SUCCESS",
                    null,
                    context,
                    Map.of(
                            "name",
                            planAuditName(plan),
                            "beforeState",
                            "ACTIVE",
                            "afterState",
                            "STOPPED"));
        }
        return view(plan);
    }

    @Transactional
    public void delete(String id, String version, AuditContextDto context) {
        var actor = access.lockActor();
        var plan = lockOwnedPlan(id, version, actor.userId());
        targets.delete(
                new LambdaQueryWrapper<CameraStatusPlanTargetEntity>()
                        .eq(CameraStatusPlanTargetEntity::getPlanId, plan.getId()));
        plans.deleteById(plan.getId());
        audit.record(
                actor.userId(),
                "CAMERA_STATUS_PLAN",
                plan.getId(),
                "CAMERA_STATUS_PLAN_DELETE",
                "SUCCESS",
                null,
                context,
                Map.of(
                        "name",
                        planAuditName(plan),
                        "beforeState",
                        plan.getState(),
                        "targetCount",
                        Integer.toString(plan.getTargetCount())));
    }

    @Transactional
    public CameraStatusPlanVo resume(String id, String version, AuditContextDto context) {
        var actor = access.lockActor();
        var plan = lockOwnedPlan(id, version, actor.userId());
        if ("ACTIVE".equals(plan.getState())) return view(plan);
        if (!"STOPPED".equals(plan.getState()) || !now().isBefore(plan.getEndAt()))
            throw error(ErrorCode.CONFLICT).diagnosed("PLAN_EXPIRED");
        requireActivePlanQuota(actor.userId());
        var items = targets.forPlan(plan.getId());
        var chosen =
                profiles.selectByIds(
                        items.stream().map(CameraStatusPlanTargetEntity::getProfileId).toList());
        if (chosen.size() != items.size())
            throw error(ErrorCode.CONFLICT).diagnosed("PLAN_TARGET_NOT_CHECKABLE");
        var profileIds = chosen.stream().map(CameraProfileEntity::getId).toList();
        boolean checkVideo = Boolean.TRUE.equals(plan.getCheckVideo());
        var streamProfiles = rtsp.streamProfiles(profileIds);
        requireMediaForStreamTargets("MEDIA".equals(plan.getLayer()) || checkVideo, streamProfiles);
        var batches = batches(chosen, rtsp.platformProfiles(profileIds));
        requireDispatchCapacity(
                batches.size(),
                plan.getMediaTargetCount(),
                plan.getIntervalMinutes(),
                checkVideo ? Math.max(0, plan.getMediaTargetCount() - streamProfiles.size()) : 0,
                "PLAN_CAPACITY_EXCEEDED");
        long intervalMs = plan.getIntervalMinutes() * 60_000L;
        var start = now().plusSeconds(1);
        var byProfile =
                items.stream()
                        .collect(
                                Collectors.toMap(
                                        CameraStatusPlanTargetEntity::getProfileId, t -> t));
        for (int index = 0; index < batches.size(); index++) {
            for (var profile : batches.get(index)) {
                var target = byProfile.get(profile.getId());
                if (Boolean.TRUE.equals(target.getBlocked()))
                    throw error(ErrorCode.CONFLICT).diagnosed("PLAN_TARGET_NOT_CHECKABLE");
                if (!status.planActorAllowed(actor.userId(), target.getChannelId()))
                    throw error(ErrorCode.CONFLICT).diagnosed("ACTOR_REVOKED");
                target.setNextAt(start.plusNanos(index * intervalMs / batches.size() * 1_000_000));
                targets.updateById(target);
            }
        }
        plan.setState("ACTIVE");
        plan.setVersion(plan.getVersion() + 1);
        plan.setUpdatedAt(now());
        plans.updateById(plan);
        audit.record(
                actor.userId(),
                "CAMERA_STATUS_PLAN",
                plan.getId(),
                "CAMERA_STATUS_PLAN_RESUME",
                "SUCCESS",
                null,
                context,
                Map.of("beforeState", "STOPPED", "afterState", "ACTIVE"));
        return view(plan);
    }

    public void tick() {
        scheduler.tick();
    }

    private CameraStatusPlanEntity lockOwnedPlan(String id, String version, long actorUserId) {
        var plan = plans.lock(DecimalInput.id(id, "planId"));
        if (plan == null || plan.getActorUserId() != actorUserId) throw error(ErrorCode.NOT_FOUND);
        if (plan.getVersion() != DecimalInput.version(version, "version"))
            throw error(ErrorCode.CONFLICT).diagnosed("PLAN_VERSION_CHANGED");
        return plan;
    }

    private void requireActivePlanQuota(long actorUserId) {
        if (plans.selectCount(
                        new LambdaQueryWrapper<CameraStatusPlanEntity>()
                                .eq(CameraStatusPlanEntity::getActorUserId, actorUserId)
                                .eq(CameraStatusPlanEntity::getState, "ACTIVE")
                                .gt(CameraStatusPlanEntity::getEndAt, now()))
                >= 10) throw error(ErrorCode.RATE_LIMITED).diagnosed("PLAN_ACTIVE_LIMIT");
    }

    private static void requireMediaForStreamTargets(boolean includesMedia, Set<Long> streams) {
        if (!includesMedia && !streams.isEmpty())
            throw error(ErrorCode.CONFLICT).diagnosed("STATUS_LAYER_NOT_APPLICABLE");
    }

    private void requireDispatchCapacity(
            int batchCount,
            int mediaTargetCount,
            int intervalMinutes,
            int videoAfterControl,
            String mediaDiagnosis) {
        double capacity =
                Math.min(
                        60.0,
                        Math.min(
                                60_000.0 / properties.getStartIntervalMs(),
                                properties.getWorkerThreads()
                                        * 60_000.0
                                        / properties.getProbeTimeoutMs()));
        double rate = (batchCount + videoAfterControl) * 1.0 / intervalMinutes;
        if (plans.requestsPerMinute(
                                now(),
                                rtsp.upstreamKinds(),
                                CameraStreamProtocol.streamKinds(),
                                PlatformStatusAdapter.MAX_BATCH_SIZE)
                        + rate
                > capacity) throw error(ErrorCode.RATE_LIMITED).diagnosed("PLAN_CAPACITY_EXCEEDED");
        if (mediaTargetCount > 0
                && plans.mediaTargetsPerMinute(now()) + mediaTargetCount * 1.0 / intervalMinutes
                        > 60.0 / 21) throw error(ErrorCode.RATE_LIMITED).diagnosed(mediaDiagnosis);
    }

    private List<List<CameraProfileEntity>> batches(
            List<CameraProfileEntity> chosen, Set<Long> platform) {
        var result = new ArrayList<List<CameraProfileEntity>>();
        var bySource = new LinkedHashMap<Long, List<CameraProfileEntity>>();
        for (var profile : chosen) {
            if (!platform.contains(profile.getId())) {
                result.add(List.of(profile));
                continue;
            }
            var batch = bySource.get(profile.getSourceId());
            if (batch == null || batch.size() == PlatformStatusAdapter.MAX_BATCH_SIZE) {
                batch = new ArrayList<>();
                bySource.put(profile.getSourceId(), batch);
                result.add(batch);
            }
            batch.add(profile);
        }
        return result;
    }

    private LocalDateTime now() {
        return PlatformTime.nowMillis(clock);
    }

    private static String planAuditName(CameraStatusPlanEntity plan) {
        return plan.getName() != null && !plan.getName().isBlank()
                ? plan.getName()
                : "巡检任务 " + plan.getId();
    }

    private CameraStatusPlanVo view(CameraStatusPlanEntity plan) {
        return new CameraStatusPlanVo(
                plan.getId().toString(),
                plan.getName(),
                plan.getState(),
                plan.getIntervalMinutes(),
                plan.getTargetCount(),
                plan.getStartAt().atZone(PlatformTime.ZONE).toInstant(),
                plan.getEndAt().atZone(PlatformTime.ZONE).toInstant(),
                plan.getVersion().toString(),
                plan.getBlockedCount() == null ? 0 : plan.getBlockedCount(),
                "ACTIVE".equals(plan.getState()) && plan.getNextAt() != null
                        ? plan.getNextAt().atZone(PlatformTime.ZONE).toInstant()
                        : null,
                plan.getLastReasonCode(),
                plan.getSuccessCount() == null
                        ? null
                        : new CameraStatusPlanVo.Progress(
                                plan.getSuccessCount(),
                                plan.getFailedCount(),
                                plan.getPendingCount(),
                                plan.getSkippedCount(),
                                plan.getUnknownCount()),
                clock.instant(),
                CameraStatusLayer.valueOf(plan.getLayer()),
                plan.getDispatchMode(),
                plan.getParallelism(),
                Boolean.TRUE.equals(plan.getCheckVideo()));
    }

    private static BusinessException error(ErrorCode code) {
        return BusinessException.error(code);
    }
}

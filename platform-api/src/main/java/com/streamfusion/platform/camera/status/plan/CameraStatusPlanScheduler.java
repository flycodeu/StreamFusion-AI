package com.streamfusion.platform.camera.status.plan;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.locator.PlatformStatusAdapter;
import com.streamfusion.platform.camera.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.service.CameraRtspTargetService;
import com.streamfusion.platform.camera.status.CameraStatusProperties;
import com.streamfusion.platform.camera.status.execution.CameraStatusService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.system.access.mapper.AccessMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes periodic status-plan ticks: expires finished plans, dispatches due control/platform and
 * follow-up video checks in short fenced transactions, and purges aged inactive plans.
 */
@Component
@RequiredArgsConstructor
public class CameraStatusPlanScheduler {
    private final CameraStatusPlanMapper plans;
    private final CameraStatusPlanTargetMapper targets;
    private final CameraProfileMapper profiles;
    private final CameraRtspTargetService rtsp;
    private final AccessMapper coordination;
    private final CameraStatusService status;
    private final CameraStatusProperties properties;
    private final PlatformTransactionManager manager;
    private final Clock clock;

    public void tick() {
        plans.update(
                null,
                new LambdaUpdateWrapper<CameraStatusPlanEntity>()
                        .eq(CameraStatusPlanEntity::getState, "ACTIVE")
                        .le(CameraStatusPlanEntity::getEndAt, now())
                        .set(CameraStatusPlanEntity::getState, "EXPIRED")
                        .set(CameraStatusPlanEntity::getUpdatedAt, now())
                        .setIncrBy(CameraStatusPlanEntity::getVersion, 1));
        for (var ready : targets.readyVideo(now())) {
            Long checkId = new TransactionTemplate(manager).execute(tx -> prepareVideo(ready));
            if (checkId != null) status.dispatch(checkId, null);
        }
        var visited = new HashSet<Long>();
        var dueTargets = targets.due(now());
        var upstream =
                rtsp.platformProfiles(
                        dueTargets.stream()
                                .map(CameraStatusPlanTargetEntity::getProfileId)
                                .distinct()
                                .toList());
        for (var due : dueTargets) {
            if (!visited.add(due.getId())) continue;
            var platformBatch =
                    upstream.contains(due.getProfileId())
                            ? targets.duePlatformBatch(
                                    due.getPlanId(),
                                    due.getProfileId(),
                                    now(),
                                    PlatformStatusAdapter.MAX_BATCH_SIZE)
                            : List.<CameraStatusPlanTargetEntity>of();
            boolean batched = !platformBatch.isEmpty();
            var candidates = batched ? platformBatch : List.of(due);
            candidates.forEach(target -> visited.add(target.getId()));
            List<Long> checkIds =
                    new TransactionTemplate(manager)
                            .execute(tx -> prepareDue(due, candidates, batched));
            if (checkIds != null && !checkIds.isEmpty()) {
                if (batched && checkIds.size() > 1) status.dispatchBatch(checkIds);
                else checkIds.forEach(id -> status.dispatch(id, null));
            }
        }
        var old =
                plans.selectList(
                        new LambdaQueryWrapper<CameraStatusPlanEntity>()
                                .ne(CameraStatusPlanEntity::getState, "ACTIVE")
                                .le(
                                        CameraStatusPlanEntity::getEndAt,
                                        now().minusDays(properties.getRetentionDays()))
                                .orderByAsc(CameraStatusPlanEntity::getEndAt)
                                .last("LIMIT 20"));
        for (var plan : old)
            new TransactionTemplate(manager)
                    .execute(
                            tx -> {
                                targets.delete(
                                        new LambdaQueryWrapper<CameraStatusPlanTargetEntity>()
                                                .eq(
                                                        CameraStatusPlanTargetEntity::getPlanId,
                                                        plan.getId()));
                                plans.deleteById(plan.getId());
                                return null;
                            });
    }

    /** The plan/target lock makes the persisted connection-to-video hand-off single-use. */
    private Long prepareVideo(CameraStatusPlanTargetEntity candidate) {
        coordination.lockSuperAdminRole();
        var plan = plans.lock(candidate.getPlanId());
        if (plan == null
                || !"ACTIVE".equals(plan.getState())
                || !Boolean.TRUE.equals(plan.getCheckVideo())
                || !now().isBefore(plan.getEndAt())
                || plans.pending(plan.getId(), now()) >= plan.getParallelism()) return null;
        var target = targets.lock(candidate.getId());
        if (target == null
                || target.getBlocked()
                || target.getReasonCode() != null
                || !now().isBefore(target.getNextAt())
                || !Objects.equals(candidate.getLastCheckId(), target.getLastCheckId()))
            return null;
        try {
            var check = status.createScheduledVideo(plan, target);
            if (check == null) return null;
            target.setLastCheckId(Long.valueOf(check.checkId()));
            targets.updateById(target);
            return target.getLastCheckId();
        } catch (BusinessException ex) {
            target.setReasonCode("CONFIGURATION_UNAVAILABLE");
        } catch (CameraAdapterException ex) {
            target.setReasonCode(ex.reasonCode());
            if ("CONFIGURATION_CHANGED".equals(ex.reasonCode())) target.setBlocked(true);
        }
        targets.updateById(target);
        return null;
    }

    /** One transaction reserves request capacity, then creates individually fenced checks. */
    private List<Long> prepareDue(
            CameraStatusPlanTargetEntity seed,
            List<CameraStatusPlanTargetEntity> candidates,
            boolean batched) {
        coordination.lockSuperAdminRole();
        var plan = plans.lock(seed.getPlanId());
        if (plan == null
                || !"ACTIVE".equals(plan.getState())
                || !now().isBefore(plan.getEndAt())
                || plans.pending(plan.getId(), now()) >= plan.getParallelism()) return List.of();
        if (batched) {
            var profile = profiles.selectById(seed.getProfileId());
            if (profile == null
                    || plans.pendingRequests(now())
                            >= properties.getWorkerThreads() + properties.getQueueCapacity()
                    || plans.pendingSource(profile.getSourceId(), now()) > 0) return List.of();
        }
        var ids = new ArrayList<Long>();
        for (var candidate : candidates) {
            Long id = prepareTarget(plan, candidate.getId(), batched);
            if (id != null) ids.add(id);
        }
        return ids;
    }

    private Long prepareTarget(CameraStatusPlanEntity plan, long id, boolean batched) {
        var target = targets.lock(id);
        if (target == null || target.getBlocked() || now().isBefore(target.getNextAt()))
            return null;
        var slot = target.getNextAt();
        long interval = plan.getIntervalMinutes() * 60_000L;
        long slots = Math.max(1, Duration.between(slot, now()).toMillis() / interval + 1);
        target.setNextAt(slot.plusNanos(slots * interval * 1_000_000));
        Long created = null;
        if (!status.planActorAllowed(plan.getActorUserId(), target.getChannelId())) {
            target.setBlocked(true);
            target.setReasonCode("ACTOR_REVOKED");
        } else if (slot.isBefore(now().minusSeconds(30))) {
            target.setReasonCode("MISSED_SLOT");
        } else {
            try {
                var check = status.createScheduled(plan, target, slot, batched);
                created = Long.valueOf(check.checkId());
                target.setLastCheckId(created);
                target.setReasonCode(null);
            } catch (BusinessException ex) {
                target.setReasonCode("CONFIGURATION_UNAVAILABLE");
            } catch (CameraAdapterException ex) {
                target.setReasonCode(ex.reasonCode());
                if ("CONFIGURATION_CHANGED".equals(ex.reasonCode())
                        || "STATUS_LAYER_NOT_APPLICABLE".equals(ex.reasonCode()))
                    target.setBlocked(true);
            }
        }
        targets.updateById(target);
        return created;
    }

    private LocalDateTime now() {
        return PlatformTime.nowMillis(clock);
    }
}

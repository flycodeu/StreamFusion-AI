package com.streamfusion.platform.camera.status.plan;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.user.pojo.enums.UserStatus;
import com.streamfusion.platform.system.user.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Validates the plan owner and locks the camera target within evidence reservation or completion.
 */
@Service
@RequiredArgsConstructor
public class CameraEvidencePlanAccess {
    private final CameraStatusPlanMapper plans;
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraAccessService cameraAccess;
    private final AccessService access;
    private final CurrentUserService current;
    private final UserService users;

    public void requireEvidenceTarget(
            long planId, long cameraId, long profileId, boolean requireActive) {
        CameraStatusPlanEntity plan = plans.lock(planId);
        if (plan == null || plan.getActorUserId() == null)
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        if (requireActive && !"ACTIVE".equals(plan.getState()))
            throw BusinessException.error(ErrorCode.CONFLICT).diagnosed("EVIDENCE_PLAN_INACTIVE");
        var owner = users.lockById(plan.getActorUserId());
        if (owner == null
                || owner.getStatus() != UserStatus.NORMAL.getCode()
                || CurrentUserService.requiresPasswordChange(owner)
                || !current.hasModuleAccess(owner.getId(), "camera"))
            throw BusinessException.error(ErrorCode.FORBIDDEN);
        CameraChannelEntity camera =
                channels.selectOne(
                        new LambdaQueryWrapper<CameraChannelEntity>()
                                .eq(CameraChannelEntity::getId, cameraId)
                                .last("FOR UPDATE"));
        CameraProfileEntity profile =
                profiles.selectOne(
                        new LambdaQueryWrapper<CameraProfileEntity>()
                                .eq(CameraProfileEntity::getId, profileId)
                                .last("FOR UPDATE"));
        if (camera == null
                || !"ENABLED".equals(camera.getLifecycle())
                || profile == null
                || !Boolean.TRUE.equals(profile.getEnabled())
                || !cameraIdEquals(profile.getChannelId(), cameraId)
                || !cameraAccess.visible(
                        cameraId,
                        new CameraAccessService.Actor(
                                owner.getId(), access.isSuperAdmin(owner.getId()))))
            throw BusinessException.error(ErrorCode.FORBIDDEN);
    }

    private static boolean cameraIdEquals(Long id, long expected) {
        return id != null && id == expected;
    }
}

package com.streamfusion.platform.monitor.onlineuser.service.impl;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.VersionCounter;
import com.streamfusion.platform.monitor.loginrecord.service.LoginRecordService;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.user.pojo.entity.UserEntity;
import com.streamfusion.platform.system.user.service.UserService;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 单账号强制下线事务执行器，供单条与批量流程共用且互相独立提交/回滚。 */
@Component
@RequiredArgsConstructor
public class OnlineUserForceLogoutExecutor {
    private final AccessWriteLock coordination;
    private final AccessService access;
    private final ModuleAuthorizationService moduleAuthorization;
    private final UserService users;
    private final LoginRecordService loginRecords;
    private final AuditService audit;
    private final Clock clock;

    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW)
    public void execute(long actorId, long targetUserId, long version, AuditContextDto context) {
        if (!coordination.acquire()) {
            throw BusinessException.error(ErrorCode.FORBIDDEN);
        }
        moduleAuthorization.recheckCurrentRequest(actorId);
        UserEntity target = users.lockById(targetUserId);
        if (target == null) {
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        }
        if (Objects.equals(actorId, target.getId()) || access.isSuperAdmin(targetUserId)) {
            throw BusinessException.error(ErrorCode.PROTECTED_ACCOUNT);
        }
        if (!Objects.equals(target.getVersion(), version)) {
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        }
        VersionCounter.requireIncrementable(version);
        if (users.forceLogout(targetUserId, version, actorId, PlatformTime.now(clock)) != 1) {
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        }
        loginRecords.endAll(targetUserId, "FORCED_LOGOUT");
        Map<String, Object> summary = new HashMap<>();
        summary.put("username", target.getUsername());
        summary.put("nickname", target.getNickname());
        audit.record(
                actorId,
                "USER",
                targetUserId,
                "USER_FORCE_LOGOUT",
                "SUCCESS",
                null,
                context,
                summary);
    }
}

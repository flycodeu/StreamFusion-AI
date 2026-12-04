package com.streamfusion.platform.algorithm.catalog.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class CatalogWriteContext {
    private final AccessWriteLock coordination;
    private final CurrentUserService current;
    private final ModuleAuthorizationService authorization;
    private final AuditService audit;
    private final Clock clock;

    long actorForWrite() {
        coordination.acquire();
        long actor = current.requireNormal().getId();
        authorization.recheckCurrentRequest(actor);
        return actor;
    }

    void audit(
            long actor,
            String type,
            long id,
            String action,
            AuditContextDto context,
            Map<String, ?> changes) {
        audit.record(actor, type, id, action, "SUCCESS", null, context, changes);
    }

    LocalDateTime now() {
        return PlatformTime.now(clock);
    }

    long newId() {
        return IdWorker.getId();
    }
}

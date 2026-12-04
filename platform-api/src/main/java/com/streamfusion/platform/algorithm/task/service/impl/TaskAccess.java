package com.streamfusion.platform.algorithm.task.service.impl;

import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@lombok.Getter
@lombok.experimental.Accessors(fluent = true)
@RequiredArgsConstructor
class TaskAccess {
    final CameraAccessService cameras;
    private final CurrentUserService users;

    Actor actor(boolean write) {
        var actor = write ? cameras.lockActor() : cameras.readActor();
        if (!users.hasModuleAccess(actor.userId(), "camera"))
            throw BusinessException.error(ErrorCode.FORBIDDEN);
        return actor;
    }
}

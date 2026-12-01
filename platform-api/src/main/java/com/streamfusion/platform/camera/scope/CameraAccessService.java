package com.streamfusion.platform.camera.scope;

import com.streamfusion.platform.camera.group.CameraGroupTree;
import com.streamfusion.platform.camera.group.mapper.CameraGroupMapper;
import com.streamfusion.platform.camera.request.CameraInputRules;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.logging.SqlLogContext;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
@RequiredArgsConstructor
public class CameraAccessService {
    private static final String READ_ACTOR_ATTRIBUTE =
            CameraAccessService.class.getName() + ".readActor";

    public record Actor(long userId, boolean superAdmin) {}

    public record Visibility(boolean superAdmin, long userId, List<Long> groupIds) {}

    private final AccessWriteLock coordination;
    private final AccessService access;
    private final CurrentUserService current;
    private final ModuleAuthorizationService authorization;
    private final CameraGroupMapper groups;
    private final CameraScopeMapper scopes;

    /**
     * Resolves the non-locking read actor for the current request, reusing the module entry
     * authorization verified milliseconds earlier by {@code ModuleAuthorizationInterceptor}. All
     * mutating workflows must use {@link #lockActor()} instead so module/account state is rechecked
     * after acquiring the coordination lock.
     */
    public Actor readActor() {
        HttpServletRequest request = currentRequestOrNull();
        if (request != null && request.getAttribute(READ_ACTOR_ATTRIBUTE) instanceof Actor cached) {
            return cached;
        }
        try (var ignored = SqlLogContext.enterGuardScope()) {
            Long verifiedUserId = authorization.verifiedRequestUserIdOrNull();
            long userId;
            if (verifiedUserId != null) {
                userId = verifiedUserId;
            } else {
                var user = current.requireNormal();
                authorization.recheckCurrentRequest(user.getId());
                userId = user.getId();
            }
            Actor actor = new Actor(userId, access.isSuperAdmin(userId));
            if (request != null) {
                request.setAttribute(READ_ACTOR_ATTRIBUTE, actor);
            }
            return actor;
        }
    }

    public Actor lockActor() {
        try (var ignored = SqlLogContext.enterGuardScope()) {
            coordination.acquire();
            var user = current.requireNormal();
            authorization.recheckCurrentRequest(user.getId());
            Actor actor = new Actor(user.getId(), access.isSuperAdmin(user.getId()));
            HttpServletRequest request = currentRequestOrNull();
            if (request != null) {
                request.setAttribute(READ_ACTOR_ATTRIBUTE, actor);
            }
            return actor;
        }
    }

    private static HttpServletRequest currentRequestOrNull() {
        return RequestContextHolder.getRequestAttributes()
                        instanceof ServletRequestAttributes servlet
                ? servlet.getRequest()
                : null;
    }

    public void requireSuper(Actor actor) {
        if (!actor.superAdmin()) throw BusinessException.error(ErrorCode.FORBIDDEN);
    }

    public Visibility visibility(Actor actor) {
        return visibility(
                actor, actor.superAdmin() ? null : new CameraGroupTree(groups.allBounded()));
    }

    /**
     * Reuses a caller's request-local group snapshot; no authorization is cached across requests.
     */
    public Visibility visibility(Actor actor, CameraGroupTree tree) {
        return new Visibility(
                actor.superAdmin(),
                actor.userId(),
                actor.superAdmin()
                        ? List.of()
                        : tree.descendants(scopes.grantedGroups(actor.userId())));
    }

    public void requireVisible(long cameraId, Actor actor) {
        if (!visible(cameraId, actor)) throw BusinessException.error(ErrorCode.NOT_FOUND);
    }

    public boolean visible(long cameraId, Actor actor) {
        return scopes.visibleCamera(cameraId, visibility(actor)) == 1;
    }

    public void requireEnabledOwner(long channelId) {
        if (scopes.enabledOwner(channelId) != 1)
            throw BusinessException.error(ErrorCode.CONFLICT).diagnosed("DEVICE_DISABLED");
    }

    /** Reuses the identity domain's role predicate in bounded batches, never one query per user. */
    public Set<Long> superAdminIds(Collection<Long> userIds) {
        List<Long> ids = userIds.stream().distinct().sorted().toList();
        CameraInputRules.bounded(ids.size());
        Set<Long> result = new HashSet<>();
        for (int offset = 0; offset < ids.size(); offset += 1000)
            for (var role :
                    access.findRolesForUsers(
                            ids.subList(offset, Math.min(offset + 1000, ids.size()))))
                if ("SUPER_ADMIN".equals(role.getCode())) result.add(role.getUserId());
        return result;
    }
}

package com.streamfusion.platform.system.auth.service;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.config.AuthProperties;
import com.streamfusion.platform.system.auth.pojo.dto.SessionPrincipalDto;
import com.streamfusion.platform.system.user.pojo.entity.UserEntity;
import com.streamfusion.platform.system.user.pojo.enums.UserStatus;
import com.streamfusion.platform.system.user.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
@RequiredArgsConstructor
public class CurrentUserService {
    private static final String ONE_SHOT_ENTRY_USER =
            CurrentUserService.class.getName() + ".entryUser";

    private final UserService users;
    private final AccessService access;
    private final AuthProperties properties;
    private final Clock clock;

    public SessionPrincipalDto principal() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof SessionPrincipalDto principal)) {
            throw BusinessException.error(ErrorCode.UNAUTHORIZED);
        }
        return principal;
    }

    /**
     * Offers the verified filter-entry user strictly for pre-transaction interceptor checks; active
     * transactions and post-lock rechecks always query the database fresh.
     */
    public void offerEntryUser(HttpServletRequest request, UserEntity user) {
        if (request != null && user != null) {
            request.setAttribute(ONE_SHOT_ENTRY_USER, user);
        }
    }

    public static void clearEntryUser(HttpServletRequest request) {
        if (request != null) {
            request.removeAttribute(ONE_SHOT_ENTRY_USER);
        }
    }

    public UserEntity requireUser() {
        SessionPrincipalDto principal = principal();
        UserEntity cached = consumeEntryUser(principal.getUserId());
        if (cached != null) {
            validate(principal, cached);
            return cached;
        }
        UserEntity user = users.getById(principal.getUserId());
        validate(principal, user);
        return user;
    }

    private static UserEntity consumeEntryUser(long userId) {
        if (!(RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attrs)) {
            return null;
        }
        HttpServletRequest request = attrs.getRequest();
        Object candidate = request.getAttribute(ONE_SHOT_ENTRY_USER);
        if (candidate == null) return null;
        request.removeAttribute(ONE_SHOT_ENTRY_USER);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return null;
        }
        if (candidate instanceof UserEntity user
                && user.getId() != null
                && user.getId() == userId) {
            return user;
        }
        return null;
    }

    public void validate(SessionPrincipalDto principal, UserEntity user) {
        if (user == null
                || user.getStatus() == UserStatus.BANNED.getCode()
                || user.getSessionVersion() != principal.getSessionVersion()
                || !clock.instant()
                        .isBefore(
                                principal
                                        .getAuthenticatedAt()
                                        .plus(properties.absoluteTimeout()))) {
            throw BusinessException.error(ErrorCode.UNAUTHORIZED);
        }
    }

    public UserEntity requireNormal() {
        UserEntity user = requireUser();
        if (requiresPasswordChange(user))
            throw BusinessException.error(ErrorCode.PASSWORD_CHANGE_REQUIRED);
        return user;
    }

    /** Returns whether the current user has the controller's whole menu/function module. */
    public boolean hasModuleAccess(long userId, String module) {
        return access.hasModuleAccess(userId, module);
    }

    public static boolean requiresPasswordChange(UserEntity user) {
        return user.getStatus() == UserStatus.PENDING_PASSWORD.getCode()
                || Boolean.TRUE.equals(user.getMustChangePassword());
    }
}

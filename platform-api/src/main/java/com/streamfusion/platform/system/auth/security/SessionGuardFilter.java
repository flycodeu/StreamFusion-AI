package com.streamfusion.platform.system.auth.security;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.logging.SqlLogContext;
import com.streamfusion.platform.common.web.ApiErrorWriter;
import com.streamfusion.platform.common.web.RequestDiagnostics;
import com.streamfusion.platform.monitor.loginrecord.service.LoginRecordService;
import com.streamfusion.platform.system.auth.pojo.dto.SessionPrincipalDto;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

@RequiredArgsConstructor
public class SessionGuardFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(SessionGuardFilter.class);
    private static final Set<String> LIMITED =
            Set.of(
                    "GET /auth/csrf",
                    "GET /auth/me",
                    "GET /auth/password-policy",
                    "PUT /auth/password",
                    "POST /auth/logout");
    private final CurrentUserService current;
    private final ApiErrorWriter writer;
    private final LoginRecordService loginRecords;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String route = request.getRequestURI().substring(request.getContextPath().length());
        String method = "HEAD".equals(request.getMethod()) ? "GET" : request.getMethod();
        boolean preparingCsrf = "GET".equals(method) && "/auth/csrf".equals(route);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)) {
            boolean proceedPreparedCsrf = false;
            try (var ignored = SqlLogContext.enterGuardScope()) {
                var user = current.requireUser();
                current.offerEntryUser(request, user);
                request.setAttribute(RequestDiagnostics.AUTHENTICATED_ACTOR, user.getId());
                loginRecords.observe(request);
                if (CurrentUserService.requiresPasswordChange(user)
                        && !LIMITED.contains(method + " " + route)) {
                    throw BusinessException.error(ErrorCode.PASSWORD_CHANGE_REQUIRED);
                }
            } catch (BusinessException ex) {
                CurrentUserService.clearEntryUser(request);
                BusinessException reported = ex;
                try (var ignored = SqlLogContext.enterGuardScope()) {
                    if (ex.code() == ErrorCode.UNAUTHORIZED) {
                        var activity = loginRecords.activity(request);
                        if (!preparingCsrf
                                && authentication.getPrincipal()
                                        instanceof SessionPrincipalDto principal) {
                            reported = loginRecords.endedSession(principal, activity);
                        }
                        // Preparing a fresh login is an explicit anonymous-session transition.
                        // Its successful response must be allowed to carry the new CSRF cookie.
                        if (!preparingCsrf) SessionCookieProtectionFilter.revoked(request);
                        SecurityContextHolder.clearContext();
                        var session = request.getSession(false);
                        if (session != null) session.invalidate();
                        try {
                            loginRecords.end(activity, "SESSION_INVALIDATED", false);
                        } catch (RuntimeException failure) {
                            if (!SessionDependencyFilter.dependencyFailure(failure)) throw failure;
                            LOG.warn("Invalidated session history update unavailable");
                        }
                        if (preparingCsrf) {
                            proceedPreparedCsrf = true;
                        }
                    }
                }
                if (proceedPreparedCsrf) {
                    chain.doFilter(request, response);
                    return;
                }
                writer.write(request, response, reported.code(), reported.safeDetails());
                return;
            }
        }
        try {
            chain.doFilter(request, response);
        } finally {
            CurrentUserService.clearEntryUser(request);
        }
    }
}

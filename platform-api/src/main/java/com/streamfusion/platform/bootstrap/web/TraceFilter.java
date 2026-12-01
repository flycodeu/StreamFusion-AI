package com.streamfusion.platform.bootstrap.web;

import com.streamfusion.platform.common.logging.LogRedactor;
import com.streamfusion.platform.common.logging.SqlLogContext;
import com.streamfusion.platform.common.security.ModuleRegistry;
import com.streamfusion.platform.common.web.ApiErrorWriter;
import com.streamfusion.platform.common.web.RequestDiagnostics;
import com.streamfusion.platform.monitor.diagnostics.DiagnosticLog;
import com.streamfusion.platform.monitor.security.SecurityMonitor;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(TraceFilter.class);
    private static final Logger SQL_HTTP_LOG = LoggerFactory.getLogger("sql.safe.http");
    private static final Logger GUARD_HTTP_LOG = LoggerFactory.getLogger("sql.guard.http");
    private static final Pattern VALID_TRACE = Pattern.compile("^[a-f0-9]{32}$");
    private static final Pattern VALID_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,79}$");
    private static final long SILENT_POLL_SLOW_MS = 200L;

    private final ModuleRegistry modules;
    private final DiagnosticLog diagnostics;
    private final SecurityMonitor security;

    public TraceFilter(
            ModuleRegistry modules, DiagnosticLog diagnostics, SecurityMonitor security) {
        this.modules = modules;
        this.diagnostics = diagnostics;
        this.security = security;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String previousTrace = MDC.get("traceId");
        String traceId = resolveOrAssignTraceId(request, response);
        MDC.put("traceId", traceId);
        if (modules.matchesRequest(request))
            request.setAttribute(ApiErrorWriter.MODULE_REQUEST_ATTRIBUTE, Boolean.TRUE);
        if (ApiErrorWriter.isBusinessRequest(request))
            response.setHeader("Cache-Control", "no-store");

        String marker = TraceFilter.class.getName();
        var completion = (Completion) request.getAttribute(marker);
        if (completion == null) {
            completion = new Completion(request, response);
            request.setAttribute(marker, completion);
            logStart(request);
        }

        SqlLogContext.ScopeToken sqlScope = SqlLogContext.enterHttpScope(completion.sqlStats);
        try {
            chain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException ex) {
            request.setAttribute(RequestDiagnostics.EXCEPTION, ex);
            completion.failed = true;
            throw ex;
        } finally {
            SqlLogContext.exitHttpScope(sqlScope);
            if (request.isAsyncStarted()) {
                if (completion.listening.compareAndSet(false, true)) {
                    try {
                        request.getAsyncContext().addListener(completion);
                    } catch (IllegalStateException ex) {
                        completion.finish();
                    }
                }
            } else completion.finish();
            if (previousTrace == null) MDC.remove("traceId");
            else MDC.put("traceId", previousTrace);
        }
    }

    private static String resolveOrAssignTraceId(
            HttpServletRequest request, HttpServletResponse response) {
        String id = (String) request.getAttribute("traceId");
        if (id == null) {
            String incoming = request.getHeader("X-Trace-Id");
            id =
                    incoming != null && VALID_TRACE.matcher(incoming).matches()
                            ? incoming
                            : UUID.randomUUID().toString().replace("-", "");
            request.setAttribute("traceId", id);
        }
        response.setHeader("X-Trace-Id", id);
        return id;
    }

    private static void logStart(HttpServletRequest request) {
        String path = sanitizePath(request.getRequestURI());
        if (path == null) return;
        String context = request.getContextPath();
        String rel =
                context != null && !context.isEmpty() && path.startsWith(context)
                        ? path.substring(context.length())
                        : path;
        Logger target = "/auth/session".equals(rel) ? GUARD_HTTP_LOG : SQL_HTTP_LOG;
        if (!target.isDebugEnabled()) return;
        String query = LogRedactor.redactQuery(request.getQueryString());
        if (query == null) target.debug("--> {} {}", request.getMethod(), path);
        else target.debug("--> {} {} query={}", request.getMethod(), path, query);
    }

    private static String sanitizePath(String uri) {
        if (uri == null || uri.isBlank()) return null;
        String clean = uri.replaceAll("[\\r\\n\\t\\s]+", "");
        return clean.length() > 200 ? clean.substring(0, 200) + "..." : clean;
    }

    private final class Completion implements AsyncListener {
        private final HttpServletRequest request;
        private final HttpServletResponse response;
        private final SqlLogContext.RequestStats sqlStats = new SqlLogContext.RequestStats();
        private final long start = System.nanoTime();
        private final AtomicBoolean written = new AtomicBoolean();
        private final AtomicBoolean listening = new AtomicBoolean();
        private volatile boolean failed;

        Completion(HttpServletRequest request, HttpServletResponse response) {
            this.request = request;
            this.response = response;
        }

        void finish() {
            if (!written.compareAndSet(false, true)) return;
            long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            int status = failed ? Math.max(500, response.getStatus()) : response.getStatus();
            Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String traceId = (String) request.getAttribute("traceId");
            String previous = MDC.get("traceId");
            if (traceId != null) MDC.put("traceId", traceId);
            try {
                emitAccessLog(route, status, duration);
            } finally {
                if (previous == null) MDC.remove("traceId");
                else MDC.put("traceId", previous);
            }
            diagnostics.request(request, status, duration);
            security.observe(
                    request,
                    status,
                    Boolean.TRUE.equals(
                            request.getAttribute(ApiErrorWriter.MODULE_REQUEST_ATTRIBUTE)));
        }

        private void emitAccessLog(Object route, int status, long duration) {
            var msg = new StringBuilder(112);
            msg.append("method=")
                    .append(request.getMethod())
                    .append(" route=")
                    .append(route == null ? "<unmatched>" : route)
                    .append(" status=")
                    .append(status)
                    .append(" durationMs=")
                    .append(duration);
            if (route == null) {
                String path = sanitizePath(request.getRequestURI());
                if (path != null) msg.append(" path=").append(path);
            }
            if (request.getAttribute(RequestDiagnostics.ERROR_CODE) instanceof String code
                    && VALID_CODE.matcher(code).matches()) {
                msg.append(" errorCode=").append(code);
            }
            sqlStats.appendSummary(msg);
            if (status >= 500) LOG.error("{}", msg);
            else if (status >= 400) LOG.warn("{}", msg);
            else if ("/auth/session".equals(route) && duration < SILENT_POLL_SLOW_MS)
                GUARD_HTTP_LOG.debug("{}", msg);
            else LOG.info("{}", msg);
        }

        @Override
        public void onComplete(AsyncEvent event) {
            finish();
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            failed = true;
        }

        @Override
        public void onError(AsyncEvent event) {
            failed = true;
            request.setAttribute(RequestDiagnostics.EXCEPTION, event.getThrowable());
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            event.getAsyncContext().addListener(this);
        }
    }
}

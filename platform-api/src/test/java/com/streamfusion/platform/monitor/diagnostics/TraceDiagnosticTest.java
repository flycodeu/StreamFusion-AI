package com.streamfusion.platform.monitor.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.streamfusion.platform.bootstrap.web.TraceFilter;
import com.streamfusion.platform.common.logging.SqlLogContext;
import com.streamfusion.platform.common.security.ModuleRegistry;
import com.streamfusion.platform.common.web.RequestDiagnostics;
import com.streamfusion.platform.monitor.security.SecurityMonitor;
import jakarta.servlet.FilterChain;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

class TraceDiagnosticTest {
    @Test
    void logsClosedLoopStartAndCompletionWithSplitSqlCountersAndSilentSessionPoll()
            throws Exception {
        Logger traceLogger = (Logger) LoggerFactory.getLogger(TraceFilter.class);
        Logger sqlHttpLogger = (Logger) LoggerFactory.getLogger("sql.safe.http");
        Logger guardHttpLogger = (Logger) LoggerFactory.getLogger("sql.guard.http");
        Level prevTrace = traceLogger.getLevel();
        Level prevSqlHttp = sqlHttpLogger.getLevel();
        Level prevGuardHttp = guardHttpLogger.getLevel();
        traceLogger.setLevel(Level.INFO);
        sqlHttpLogger.setLevel(Level.DEBUG);
        guardHttpLogger.setLevel(Level.INFO);

        var traceAppender = new ListAppender<ILoggingEvent>();
        traceAppender.start();
        traceLogger.addAppender(traceAppender);
        var sqlHttpAppender = new ListAppender<ILoggingEvent>();
        sqlHttpAppender.start();
        sqlHttpLogger.addAppender(sqlHttpAppender);
        try {
            var filter =
                    new TraceFilter(
                            mock(ModuleRegistry.class),
                            mock(DiagnosticLog.class),
                            mock(SecurityMonitor.class));

            // 1. Business GET with query params + business & guard SQL counters
            String traceOk = "a".repeat(32);
            var okReq = new MockHttpServletRequest("GET", "/camera-devices/page");
            okReq.setQueryString("page=1&size=20&token=secret-value");
            okReq.addHeader("X-Trace-Id", traceOk);
            okReq.setAttribute(
                    HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/camera-devices/page");
            var seenSqlScope = new AtomicReference<String>();
            filter.doFilter(
                    okReq,
                    new MockHttpServletResponse(),
                    (req, res) -> {
                        seenSqlScope.set(MDC.get(SqlLogContext.HTTP_SCOPE_MDC_KEY));
                        try (var ignored = SqlLogContext.enterGuardScope()) {
                            SqlLogContext.recordSql(2_000_000L);
                        }
                        SqlLogContext.recordSql(3_000_000L);
                        SqlLogContext.recordSql(4_000_000L);
                        ((jakarta.servlet.http.HttpServletResponse) res).setStatus(200);
                    });
            assertThat(seenSqlScope.get()).isEqualTo(SqlLogContext.HTTP_SCOPE_VALUE);
            assertThat(MDC.get(SqlLogContext.HTTP_SCOPE_MDC_KEY)).isNull();

            // 2. Fast 200 /auth/session poll is silenced on INFO (routed to sql.guard.http DEBUG)
            var pollReq = new MockHttpServletRequest("GET", "/auth/session");
            pollReq.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/auth/session");
            filter.doFilter(
                    pollReq,
                    new MockHttpServletResponse(),
                    (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(200));

            // 3. 401 on unmatched route logs WARN with path and errorCode
            String traceWarn = "b".repeat(32);
            var warnReq = new MockHttpServletRequest("GET", "/auth/me");
            warnReq.addHeader("X-Trace-Id", traceWarn);
            filter.doFilter(
                    warnReq,
                    new MockHttpServletResponse(),
                    (req, res) -> {
                        req.setAttribute(RequestDiagnostics.ERROR_CODE, "UNAUTHORIZED");
                        ((jakarta.servlet.http.HttpServletResponse) res).setStatus(401);
                    });

            // 4. Async 503 logs ERROR with async MDC traceId restored
            String traceAsyncErr = "c".repeat(32);
            var asyncReq = new MockHttpServletRequest("POST", "/async/fail");
            asyncReq.addHeader("X-Trace-Id", traceAsyncErr);
            asyncReq.setAsyncSupported(true);
            var asyncRes = new MockHttpServletResponse();
            filter.doFilter(asyncReq, asyncRes, (req, res) -> req.startAsync(req, res));
            asyncRes.setStatus(503);
            asyncReq.getAsyncContext().complete();

            // Request entry logged for non-poll requests (3 entries: ok, warn, async; NOT
            // /auth/session!)
            assertThat(sqlHttpAppender.list).hasSize(3);
            assertThat(sqlHttpAppender.list.get(0).getFormattedMessage())
                    .isEqualTo(
                            "--> GET /camera-devices/page query={page=1, size=20, token=[REDACTED]}");

            // Completion logged for ok, warn, async (NOT fast 200 /auth/session!)
            assertThat(traceAppender.list).hasSize(3);

            ILoggingEvent okEvent = traceAppender.list.get(0);
            assertThat(okEvent.getLevel()).isEqualTo(Level.INFO);
            assertThat(okEvent.getFormattedMessage())
                    .startsWith("method=GET route=/camera-devices/page status=200 durationMs=")
                    .contains("sql=2(7ms)", "guardSql=1(2ms)")
                    .doesNotContain("traceId=");
            assertThat(okEvent.getMDCPropertyMap()).containsEntry("traceId", traceOk);

            ILoggingEvent warnEvent = traceAppender.list.get(1);
            assertThat(warnEvent.getLevel()).isEqualTo(Level.WARN);
            assertThat(warnEvent.getFormattedMessage())
                    .startsWith("method=GET route=<unmatched> status=401 durationMs=")
                    .contains("path=/auth/me", "errorCode=UNAUTHORIZED")
                    .doesNotContain("traceId=");
            assertThat(warnEvent.getMDCPropertyMap()).containsEntry("traceId", traceWarn);

            ILoggingEvent errEvent = traceAppender.list.get(2);
            assertThat(errEvent.getLevel()).isEqualTo(Level.ERROR);
            assertThat(errEvent.getFormattedMessage())
                    .startsWith("method=POST route=<unmatched> status=503 durationMs=")
                    .contains("path=/async/fail")
                    .doesNotContain("traceId=");
            assertThat(errEvent.getMDCPropertyMap()).containsEntry("traceId", traceAsyncErr);
        } finally {
            traceLogger.detachAppender(traceAppender);
            sqlHttpLogger.detachAppender(sqlHttpAppender);
            traceLogger.setLevel(prevTrace);
            sqlHttpLogger.setLevel(prevSqlHttp);
            guardHttpLogger.setLevel(prevGuardHttp);
        }
    }

    @Test
    void syncRejectionIsRecordedOnceWithFinalStatus() throws Exception {
        var logs = mock(DiagnosticLog.class);
        var security = mock(SecurityMonitor.class);
        var filter = new TraceFilter(mock(ModuleRegistry.class), logs, security);
        var request = new MockHttpServletRequest("POST", "/camera-status/plans");
        var response = new MockHttpServletResponse();
        FilterChain chain =
                (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(409);
        filter.doFilter(request, response, chain);
        filter.doFilter(request, response, chain);
        verify(logs, times(1)).request(eq(request), eq(409), anyLong());
        verify(security, times(1)).observe(request, 409, false);
    }

    @Test
    void asyncCompletionDoesNotLogInitialSuccessOrDuplicateDispatch() throws Exception {
        var logs = mock(DiagnosticLog.class);
        var security = mock(SecurityMonitor.class);
        var filter = new TraceFilter(mock(ModuleRegistry.class), logs, security);
        var request = new MockHttpServletRequest("GET", "/async");
        request.setAsyncSupported(true);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> req.startAsync(req, res));
        verifyNoInteractions(logs);
        verifyNoInteractions(security);
        response.setStatus(503);
        request.getAsyncContext().complete();
        verify(logs, times(1)).request(eq(request), eq(503), anyLong());
        verify(security, times(1)).observe(request, 503, false);
    }
}

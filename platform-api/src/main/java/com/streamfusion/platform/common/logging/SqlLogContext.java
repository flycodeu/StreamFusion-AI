package com.streamfusion.platform.common.logging;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.MDC;

/**
 * Request-scoped SQL execution context and phase-based split counters (business vs guard SQL) with
 * deterministic cleanup so background threads never inherit HTTP or guard state.
 */
public final class SqlLogContext {
    public static final String HTTP_SCOPE_MDC_KEY = "sqlScope";
    public static final String HTTP_SCOPE_VALUE = "http";

    private static final ThreadLocal<RequestStats> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<Integer> GUARD_DEPTH = new ThreadLocal<>();
    private static final GuardScope GUARD_EXIT =
            () -> {
                Integer depth = GUARD_DEPTH.get();
                if (depth == null || depth <= 1) GUARD_DEPTH.remove();
                else GUARD_DEPTH.set(depth - 1);
            };

    private SqlLogContext() {}

    public interface GuardScope extends AutoCloseable {
        @Override
        void close();
    }

    public static ScopeToken enterHttpScope(RequestStats stats) {
        ScopeToken token =
                new ScopeToken(MDC.get(HTTP_SCOPE_MDC_KEY), CURRENT.get(), GUARD_DEPTH.get());
        MDC.put(HTTP_SCOPE_MDC_KEY, HTTP_SCOPE_VALUE);
        GUARD_DEPTH.remove();
        if (stats != null) CURRENT.set(stats);
        return token;
    }

    public static void exitHttpScope(ScopeToken token) {
        if (token == null || token.previousMdc() == null) MDC.remove(HTTP_SCOPE_MDC_KEY);
        else MDC.put(HTTP_SCOPE_MDC_KEY, token.previousMdc());
        if (token == null || token.previousStats() == null) CURRENT.remove();
        else CURRENT.set(token.previousStats());
        if (token == null || token.previousGuardDepth() == null) GUARD_DEPTH.remove();
        else GUARD_DEPTH.set(token.previousGuardDepth());
    }

    public static GuardScope enterGuardScope() {
        Integer depth = GUARD_DEPTH.get();
        GUARD_DEPTH.set(depth == null ? 1 : depth + 1);
        return GUARD_EXIT;
    }

    public static boolean isHttpRequest() {
        return HTTP_SCOPE_VALUE.equals(MDC.get(HTTP_SCOPE_MDC_KEY));
    }

    public static boolean isGuardScope() {
        Integer depth = GUARD_DEPTH.get();
        return depth != null && depth > 0;
    }

    public static void recordSql(long durationNanos) {
        RequestStats stats = CURRENT.get();
        if (stats == null) return;
        if (isGuardScope()) stats.recordGuard(durationNanos);
        else stats.recordBusiness(durationNanos);
    }

    public record ScopeToken(
            String previousMdc, RequestStats previousStats, Integer previousGuardDepth) {}

    public static final class RequestStats {
        private final AtomicInteger businessCount = new AtomicInteger();
        private final AtomicLong businessNanos = new AtomicLong();
        private final AtomicInteger guardCount = new AtomicInteger();
        private final AtomicLong guardNanos = new AtomicLong();

        public void recordBusiness(long nanos) {
            businessCount.incrementAndGet();
            if (nanos > 0) businessNanos.addAndGet(nanos);
        }

        public void recordGuard(long nanos) {
            guardCount.incrementAndGet();
            if (nanos > 0) guardNanos.addAndGet(nanos);
        }

        public int businessCount() {
            return businessCount.get();
        }

        public long businessMs() {
            return TimeUnit.NANOSECONDS.toMillis(businessNanos.get());
        }

        public int guardCount() {
            return guardCount.get();
        }

        public long guardMs() {
            return TimeUnit.NANOSECONDS.toMillis(guardNanos.get());
        }

        public void appendSummary(StringBuilder out) {
            if (businessCount() > 0) {
                out.append(" sql=")
                        .append(businessCount())
                        .append('(')
                        .append(businessMs())
                        .append("ms)");
            }
            if (guardCount() > 0) {
                out.append(" guardSql=")
                        .append(guardCount())
                        .append('(')
                        .append(guardMs())
                        .append("ms)");
            }
        }
    }
}

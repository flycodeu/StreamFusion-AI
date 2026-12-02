package com.streamfusion.platform.common.logging;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import java.lang.reflect.Field;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.executor.statement.BaseStatementHandler;
import org.apache.ibatis.executor.statement.RoutingStatementHandler;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Plugin;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Single-line MyBatis {@link StatementHandler} SQL logger with quote-aware parameter inlining,
 * lightweight {@code SELECT} projection folding at {@code DEBUG}, slow/failed query promotion, and
 * phase-based 3-channel SLF4J routing ({@code sql.safe.*}, {@code sql.guard.*}, {@code sql.bg.*}).
 */
@Intercepts({
    @Signature(
            type = StatementHandler.class,
            method = "query",
            args = {Statement.class, ResultHandler.class}),
    @Signature(
            type = StatementHandler.class,
            method = "queryCursor",
            args = {Statement.class}),
    @Signature(
            type = StatementHandler.class,
            method = "update",
            args = {Statement.class}),
    @Signature(
            type = StatementHandler.class,
            method = "batch",
            args = {Statement.class})
})
public final class SafeSqlLoggingInterceptor implements Interceptor {
    public static final String BUSINESS_PREFIX = "sql.safe.";
    public static final String GUARD_PREFIX = "sql.guard.";
    public static final String BACKGROUND_PREFIX = "sql.bg.";

    private static final Field ROUTING_DELEGATE =
            accessibleField(RoutingStatementHandler.class, "delegate");
    private static final Field BASE_MAPPED_STATEMENT =
            accessibleField(BaseStatementHandler.class, "mappedStatement");

    private final SqlLoggingProperties properties;

    public SafeSqlLoggingInterceptor(SqlLoggingProperties properties) {
        this.properties = properties == null ? SqlLoggingProperties.defaults() : properties;
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        long startNanos = System.nanoTime();
        try {
            Object result = invocation.proceed();
            long elapsedNanos = System.nanoTime() - startNanos;
            SqlLogContext.recordSql(elapsedNanos);
            logSuccess(invocation, elapsedNanos, result);
            return result;
        } catch (Throwable ex) {
            long elapsedNanos = System.nanoTime() - startNanos;
            SqlLogContext.recordSql(elapsedNanos);
            logFailure(invocation, elapsedNanos, ex);
            throw ex;
        }
    }

    @Override
    public Object plugin(Object target) {
        return target instanceof StatementHandler ? Plugin.wrap(target, this) : target;
    }

    static String inlinePlaceholders(String sql, List<String> literals) {
        return SqlTextFormatter.inlinePlaceholders(sql, literals);
    }

    static String foldSelectProjections(String sql) {
        return SqlTextFormatter.foldSelectProjections(sql);
    }

    private void logSuccess(Invocation invocation, long elapsedNanos, Object result) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(elapsedNanos);
        boolean slow =
                properties.slowThresholdMs() > 0 && durationMs >= properties.slowThresholdMs();
        MappedStatement ms = extractMappedStatement(invocation.getTarget());
        String statementId = ms == null ? "unknown" : ms.getId();
        Logger logger = LoggerFactory.getLogger(SqlTextFormatter.resolveLoggerName(statementId));
        if (slow) {
            if (!logger.isWarnEnabled()) return;
            StatementMeta meta = buildMeta(invocation.getTarget(), ms, statementId);
            logger.warn(
                    "SLOW_SQL [{}ms {}] {} | {}",
                    durationMs,
                    SqlTextFormatter.formatOutcome(invocation.getMethod().getName(), result),
                    meta.shortStatement(),
                    SqlTextFormatter.formatSql(
                            meta.statementId(),
                            meta.boundSql(),
                            meta.configuration(),
                            properties,
                            false));
        } else if (logger.isDebugEnabled()) {
            StatementMeta meta = buildMeta(invocation.getTarget(), ms, statementId);
            logger.debug(
                    "SQL [{}ms {}] {} | {}",
                    durationMs,
                    SqlTextFormatter.formatOutcome(invocation.getMethod().getName(), result),
                    meta.shortStatement(),
                    SqlTextFormatter.formatSql(
                            meta.statementId(),
                            meta.boundSql(),
                            meta.configuration(),
                            properties,
                            properties.compactSql()));
        }
    }

    private void logFailure(Invocation invocation, long elapsedNanos, Throwable ex) {
        MappedStatement ms = extractMappedStatement(invocation.getTarget());
        String statementId = ms == null ? "unknown" : ms.getId();
        Logger logger = LoggerFactory.getLogger(SqlTextFormatter.resolveLoggerName(statementId));
        if (!logger.isErrorEnabled()) return;
        StatementMeta meta = buildMeta(invocation.getTarget(), ms, statementId);
        logger.error(
                "SQL_ERROR [{}ms error={}] {} | {}",
                TimeUnit.NANOSECONDS.toMillis(elapsedNanos),
                SqlTextFormatter.rootExceptionName(ex),
                meta.shortStatement(),
                SqlTextFormatter.formatSql(
                        meta.statementId(),
                        meta.boundSql(),
                        meta.configuration(),
                        properties,
                        false));
    }

    private static MappedStatement extractMappedStatement(Object target) {
        try {
            Object real = PluginUtils.realTarget(target);
            if (ROUTING_DELEGATE != null && real instanceof RoutingStatementHandler) {
                real = ROUTING_DELEGATE.get(real);
            }
            if (BASE_MAPPED_STATEMENT != null && real instanceof BaseStatementHandler) {
                return (MappedStatement) BASE_MAPPED_STATEMENT.get(real);
            }
            MetaObject meta = SystemMetaObject.forObject(real);
            if (meta.hasGetter("delegate.mappedStatement")) {
                return (MappedStatement) meta.getValue("delegate.mappedStatement");
            }
            if (meta.hasGetter("mappedStatement")) {
                return (MappedStatement) meta.getValue("mappedStatement");
            }
        } catch (Exception ignored) {
            // Never disrupt SQL execution.
        }
        return null;
    }

    private static StatementMeta buildMeta(Object target, MappedStatement ms, String statementId) {
        BoundSql boundSql = target instanceof StatementHandler h ? h.getBoundSql() : null;
        Configuration cfg = ms != null ? ms.getConfiguration() : null;
        if (cfg == null) {
            try {
                MetaObject meta = SystemMetaObject.forObject(PluginUtils.realTarget(target));
                if (meta.hasGetter("delegate.configuration"))
                    cfg = (Configuration) meta.getValue("delegate.configuration");
                else if (meta.hasGetter("configuration"))
                    cfg = (Configuration) meta.getValue("configuration");
            } catch (RuntimeException ignored) {
                // Never disrupt SQL execution.
            }
        }
        return new StatementMeta(
                statementId, SqlTextFormatter.shortStatement(statementId), boundSql, cfg);
    }

    private static Field accessibleField(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private record StatementMeta(
            String statementId,
            String shortStatement,
            BoundSql boundSql,
            Configuration configuration) {}
}

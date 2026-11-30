package com.streamfusion.platform.common.logging;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.sql.Statement;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.apache.ibatis.executor.statement.BaseStatementHandler;
import org.apache.ibatis.executor.statement.RoutingStatementHandler;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.ParameterMode;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Plugin;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.type.TypeHandlerRegistry;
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

    private static final int SELECT_FOLD_THRESHOLD = 120;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern LIST_SPACING = Pattern.compile("\\(\\s+|\\s+\\)|\\s+,\\s*");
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

    private void logSuccess(Invocation invocation, long elapsedNanos, Object result) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(elapsedNanos);
        boolean slow =
                properties.slowThresholdMs() > 0 && durationMs >= properties.slowThresholdMs();
        MappedStatement ms = extractMappedStatement(invocation.getTarget());
        String statementId = ms == null ? "unknown" : ms.getId();
        Logger logger = LoggerFactory.getLogger(resolveLoggerName(statementId));
        if (slow) {
            if (!logger.isWarnEnabled()) return;
            StatementMeta meta = buildMeta(invocation.getTarget(), ms, statementId);
            logger.warn(
                    "SLOW_SQL [{}ms {}] {} | {}",
                    durationMs,
                    formatOutcome(invocation.getMethod().getName(), result),
                    meta.shortStatement(),
                    formatSql(meta, false));
        } else if (logger.isDebugEnabled()) {
            StatementMeta meta = buildMeta(invocation.getTarget(), ms, statementId);
            logger.debug(
                    "SQL [{}ms {}] {} | {}",
                    durationMs,
                    formatOutcome(invocation.getMethod().getName(), result),
                    meta.shortStatement(),
                    formatSql(meta, properties.compactSql()));
        }
    }

    private void logFailure(Invocation invocation, long elapsedNanos, Throwable ex) {
        MappedStatement ms = extractMappedStatement(invocation.getTarget());
        String statementId = ms == null ? "unknown" : ms.getId();
        Logger logger = LoggerFactory.getLogger(resolveLoggerName(statementId));
        if (!logger.isErrorEnabled()) return;
        StatementMeta meta = buildMeta(invocation.getTarget(), ms, statementId);
        logger.error(
                "SQL_ERROR [{}ms error={}] {} | {}",
                TimeUnit.NANOSECONDS.toMillis(elapsedNanos),
                rootExceptionName(ex),
                meta.shortStatement(),
                formatSql(meta, false));
    }

    private String formatSql(StatementMeta meta, boolean foldLongSelect) {
        BoundSql boundSql = meta.boundSql();
        if (boundSql == null || boundSql.getSql() == null) return "<unknown-sql>";
        String normalized = WHITESPACE.matcher(boundSql.getSql()).replaceAll(" ").trim();
        List<String> literals = resolveLiterals(meta);
        String inlined = literals.isEmpty() ? normalized : inlinePlaceholders(normalized, literals);
        String tidied =
                LIST_SPACING
                        .matcher(inlined)
                        .replaceAll(m -> m.group().contains(",") ? ", " : m.group().trim());
        String display = foldLongSelect ? foldSelectProjections(tidied) : tidied;
        String safe = LogRedactor.redact(display);
        return safe.length() <= properties.maxSqlLength()
                ? safe
                : safe.substring(0, properties.maxSqlLength()) + "...(len=" + safe.length() + ")";
    }

    private List<String> resolveLiterals(StatementMeta meta) {
        List<ParameterMapping> mappings = meta.boundSql().getParameterMappings();
        if (mappings == null || mappings.isEmpty()) return List.of();
        Object paramObj = meta.boundSql().getParameterObject();
        TypeHandlerRegistry registry =
                meta.configuration() == null ? null : meta.configuration().getTypeHandlerRegistry();
        MetaObject metaObject =
                paramObj == null
                        ? null
                        : (meta.configuration() != null
                                ? meta.configuration().newMetaObject(paramObj)
                                : SystemMetaObject.forObject(paramObj));
        var literals = new ArrayList<String>(mappings.size());
        for (ParameterMapping mapping : mappings) {
            if (mapping.getMode() == ParameterMode.OUT) continue;
            String prop = mapping.getProperty();
            if (LogRedactor.isSensitiveKey(prop)) {
                literals.add("[REDACTED]");
                continue;
            }
            Object value = readParam(meta.boundSql(), paramObj, registry, metaObject, prop);
            if (isUnnamedSecretParam(meta.statementId(), prop, value)) {
                literals.add("[REDACTED]");
            } else {
                literals.add(toSqlLiteral(value, properties.maxParamLength()));
            }
        }
        return literals;
    }

    private static Object readParam(
            BoundSql boundSql,
            Object paramObj,
            TypeHandlerRegistry registry,
            MetaObject metaObject,
            String prop) {
        try {
            if (boundSql.hasAdditionalParameter(prop)) return boundSql.getAdditionalParameter(prop);
            if (paramObj == null) return null;
            if ((registry != null && registry.hasTypeHandler(paramObj.getClass()))
                    || isScalar(paramObj)) {
                return paramObj;
            }
            return metaObject == null ? null : metaObject.getValue(prop);
        } catch (RuntimeException ex) {
            return "<unreadable>";
        }
    }

    private static boolean isScalar(Object v) {
        return v instanceof CharSequence
                || v instanceof Number
                || v instanceof Boolean
                || v instanceof Enum<?>
                || v instanceof TemporalAccessor
                || v instanceof Date
                || v instanceof byte[];
    }

    private static boolean isUnnamedSecretParam(String statementId, String prop, Object value) {
        if (!(value instanceof CharSequence) || statementId == null || prop == null) return false;
        String p = prop.toLowerCase(Locale.ROOT);
        if (!p.startsWith("param") && !p.startsWith("arg") && !p.contains("mpgenval")) return false;
        String m = statementId.substring(statementId.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return m.contains("password")
                || m.contains("secret")
                || m.contains("token")
                || m.contains("credential");
    }

    private static String toSqlLiteral(Object value, int maxLen) {
        if (value == null) return "NULL";
        if (value instanceof byte[] bytes) return "'<bytes:" + bytes.length + ">'";
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value.getClass().isArray()) return "'<array:" + Array.getLength(value) + ">'";
        String clean = LogRedactor.redact(WHITESPACE.matcher(value.toString()).replaceAll(" "));
        if ("[REDACTED]".equals(clean)) return "[REDACTED]";
        if (clean.length() > maxLen) {
            clean = clean.substring(0, maxLen) + "...(len=" + clean.length() + ")";
        }
        return "'" + clean.replace("'", "''") + "'";
    }

    /**
     * Substitutes only unquoted {@code ?} bind placeholders, leaving regex/string literals intact.
     */
    static String inlinePlaceholders(String sql, List<String> literals) {
        var out = new StringBuilder(sql.length() + literals.size() * 12);
        int idx = 0;
        for (int i = 0; i < sql.length(); ) {
            char ch = sql.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                int end = skipQuoted(sql, i, ch);
                out.append(sql, i, end);
                i = end;
            } else if (ch == '?' && idx < literals.size()) {
                out.append(literals.get(idx++));
                i++;
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * Single-pass summary of lengthy {@code SELECT <cols> FROM} projections; no SQL AST parsing.
     */
    static String foldSelectProjections(String sql) {
        var out = new StringBuilder(sql.length());
        for (int i = 0; i < sql.length(); ) {
            char ch = sql.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                int end = skipQuoted(sql, i, ch);
                out.append(sql, i, end);
                i = end;
            } else if (isWordAt(sql, i, "SELECT")) {
                out.append(sql, i, i + 6);
                int start = skipSpaces(sql, i + 6);
                if (isWordAt(sql, start, "DISTINCT")) {
                    out.append(" DISTINCT");
                    start = skipSpaces(sql, start + 8);
                }
                ProjectionSpan span = scanToFrom(sql, start);
                if (span != null
                        && span.columns() > 1
                        && span.fromIndex() - start > SELECT_FOLD_THRESHOLD) {
                    out.append(" /* ").append(span.columns()).append(" cols */ ");
                    i = span.fromIndex();
                } else {
                    if (start < sql.length()) out.append(' ');
                    i = start;
                }
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    private static ProjectionSpan scanToFrom(String sql, int start) {
        int depth = 0, cols = 1;
        for (int i = start; i < sql.length(); ) {
            char ch = sql.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                i = skipQuoted(sql, i, ch);
                continue;
            }
            if (ch == '(') depth++;
            else if (ch == ')') {
                if (depth == 0) return null;
                depth--;
            } else if (ch == ',' && depth == 0) cols++;
            else if (depth == 0 && isWordAt(sql, i, "FROM")) return new ProjectionSpan(i, cols);
            i++;
        }
        return null;
    }

    private static boolean isWordAt(String s, int pos, String word) {
        int end = pos + word.length();
        return pos >= 0
                && end <= s.length()
                && (pos == 0 || !Character.isLetterOrDigit(s.charAt(pos - 1)))
                && (end == s.length() || !Character.isLetterOrDigit(s.charAt(end)))
                && s.regionMatches(true, pos, word, 0, word.length());
    }

    private static int skipSpaces(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static int skipQuoted(String s, int start, char quote) {
        for (int i = start + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') i++;
            else if (c == quote) {
                if (i + 1 < s.length() && s.charAt(i + 1) == quote) i++;
                else return i + 1;
            }
        }
        return s.length();
    }

    private static String resolveLoggerName(String statementId) {
        String prefix =
                !SqlLogContext.isHttpRequest()
                        ? BACKGROUND_PREFIX
                        : SqlLogContext.isGuardScope() ? GUARD_PREFIX : BUSINESS_PREFIX;
        return prefix + simpleMapperName(statementId);
    }

    private static String simpleMapperName(String statementId) {
        if (statementId == null || statementId.isBlank()) return "UnknownMapper";
        int methodDot = statementId.lastIndexOf('.');
        String fqn = methodDot > 0 ? statementId.substring(0, methodDot) : statementId;
        String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
        int nested = simple.lastIndexOf('$');
        return nested >= 0 && nested + 1 < simple.length() ? simple.substring(nested + 1) : simple;
    }

    private static String shortStatement(String statementId) {
        if (statementId == null || statementId.isBlank()) return "UnknownMapper.unknown";
        int dot = statementId.lastIndexOf('.');
        String method =
                dot >= 0 && dot + 1 < statementId.length()
                        ? statementId.substring(dot + 1)
                        : "unknown";
        return simpleMapperName(statementId) + "." + method;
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
        return new StatementMeta(statementId, shortStatement(statementId), boundSql, cfg);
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

    private static String formatOutcome(String method, Object result) {
        return switch (method) {
            case "query" ->
                    result instanceof Collection<?> rows ? "rows=" + rows.size() : "rows=streamed";
            case "queryCursor" -> "cursor=opened";
            case "update" -> result instanceof Number n ? "updates=" + n.longValue() : "updates=ok";
            case "batch" -> "batch=queued";
            default -> "ok=true";
        };
    }

    private static String rootExceptionName(Throwable ex) {
        Throwable root = ex;
        for (int d = 0; root.getCause() != null && root.getCause() != root && d < 5; d++) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName();
    }

    private record ProjectionSpan(int fromIndex, int columns) {}

    private record StatementMeta(
            String statementId,
            String shortStatement,
            BoundSql boundSql,
            Configuration configuration) {}
}

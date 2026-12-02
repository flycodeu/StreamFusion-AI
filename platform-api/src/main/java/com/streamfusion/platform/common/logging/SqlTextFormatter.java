package com.streamfusion.platform.common.logging;

import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.Configuration;

/**
 * Quote-aware SQL text normalization, SELECT projection folding, and 3-channel SLF4J logger naming.
 */
final class SqlTextFormatter {
    private static final int SELECT_FOLD_THRESHOLD = 120;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern LIST_SPACING = Pattern.compile("\\(\\s+|\\s+\\)|\\s+,\\s*");

    private SqlTextFormatter() {}

    static String formatSql(
            String statementId,
            BoundSql boundSql,
            Configuration configuration,
            SqlLoggingProperties properties,
            boolean foldLongSelect) {
        if (boundSql == null || boundSql.getSql() == null) return "<unknown-sql>";
        String normalized = WHITESPACE.matcher(boundSql.getSql()).replaceAll(" ").trim();
        List<String> literals =
                SqlParameterResolver.resolveLiterals(
                        statementId, boundSql, configuration, properties.maxParamLength());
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

    static String resolveLoggerName(String statementId) {
        String prefix =
                !SqlLogContext.isHttpRequest()
                        ? SafeSqlLoggingInterceptor.BACKGROUND_PREFIX
                        : SqlLogContext.isGuardScope()
                                ? SafeSqlLoggingInterceptor.GUARD_PREFIX
                                : SafeSqlLoggingInterceptor.BUSINESS_PREFIX;
        return prefix + simpleMapperName(statementId);
    }

    static String shortStatement(String statementId) {
        if (statementId == null || statementId.isBlank()) return "UnknownMapper.unknown";
        int dot = statementId.lastIndexOf('.');
        String method =
                dot >= 0 && dot + 1 < statementId.length()
                        ? statementId.substring(dot + 1)
                        : "unknown";
        return simpleMapperName(statementId) + "." + method;
    }

    static String formatOutcome(String method, Object result) {
        return switch (method) {
            case "query" ->
                    result instanceof Collection<?> rows ? "rows=" + rows.size() : "rows=streamed";
            case "queryCursor" -> "cursor=opened";
            case "update" -> result instanceof Number n ? "updates=" + n.longValue() : "updates=ok";
            case "batch" -> "batch=queued";
            default -> "ok=true";
        };
    }

    static String rootExceptionName(Throwable ex) {
        Throwable root = ex;
        for (int d = 0; root.getCause() != null && root.getCause() != root && d < 5; d++) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName();
    }

    private static String simpleMapperName(String statementId) {
        if (statementId == null || statementId.isBlank()) return "UnknownMapper";
        int methodDot = statementId.lastIndexOf('.');
        String fqn = methodDot > 0 ? statementId.substring(0, methodDot) : statementId;
        String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
        int nested = simple.lastIndexOf('$');
        return nested >= 0 && nested + 1 < simple.length() ? simple.substring(nested + 1) : simple;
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

    private record ProjectionSpan(int fromIndex, int columns) {}
}

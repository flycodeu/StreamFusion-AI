package com.streamfusion.platform.common.logging;

import java.lang.reflect.Array;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.ParameterMode;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.type.TypeHandlerRegistry;

/** Extracts and redacts MyBatis SQL bind parameter literals for safe log formatting. */
final class SqlParameterResolver {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private SqlParameterResolver() {}

    static List<String> resolveLiterals(
            String statementId, BoundSql boundSql, Configuration cfg, int maxParamLength) {
        List<ParameterMapping> mappings = boundSql.getParameterMappings();
        if (mappings == null || mappings.isEmpty()) return List.of();
        Object paramObj = boundSql.getParameterObject();
        TypeHandlerRegistry registry = cfg == null ? null : cfg.getTypeHandlerRegistry();
        MetaObject metaObject =
                paramObj == null
                        ? null
                        : (cfg != null
                                ? cfg.newMetaObject(paramObj)
                                : SystemMetaObject.forObject(paramObj));
        var literals = new ArrayList<String>(mappings.size());
        for (ParameterMapping mapping : mappings) {
            if (mapping.getMode() == ParameterMode.OUT) continue;
            String prop = mapping.getProperty();
            if (LogRedactor.isSensitiveKey(prop)) {
                literals.add("[REDACTED]");
                continue;
            }
            Object value = readParam(boundSql, paramObj, registry, metaObject, prop);
            if (isUnnamedSecretParam(statementId, prop, value)) {
                literals.add("[REDACTED]");
            } else {
                literals.add(toSqlLiteral(value, maxParamLength));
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
}

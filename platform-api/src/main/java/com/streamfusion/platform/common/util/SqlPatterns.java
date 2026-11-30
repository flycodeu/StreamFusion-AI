package com.streamfusion.platform.common.util;

/** Shared SQL {@code LIKE ... ESCAPE '!'} wildcard escaping helpers. */
public final class SqlPatterns {
    private SqlPatterns() {}

    public static String escapeLike(String value) {
        if (value == null) return null;
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    public static String containsPattern(String value) {
        return value == null ? null : "%" + escapeLike(value) + "%";
    }
}

package com.streamfusion.platform.common.logging;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration for MyBatis single-line executable SQL logging, smart long-projection folding,
 * slow-query highlighting, and length bounds.
 */
@ConfigurationProperties(prefix = "platform.logging.sql")
public record SqlLoggingProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("200") long slowThresholdMs,
        @DefaultValue("true") boolean compactSql,
        @DefaultValue("2048") int maxSqlLength,
        @DefaultValue("256") int maxParamLength) {

    public static final long DEFAULT_SLOW_THRESHOLD_MS = 200L;
    public static final int DEFAULT_MAX_SQL_LENGTH = 2048;
    public static final int DEFAULT_MAX_PARAM_LENGTH = 256;
    private static final int MIN_SQL_LENGTH = 128;
    private static final int MAX_SQL_LENGTH = 12000;
    private static final int MIN_PARAM_LENGTH = 32;
    private static final int MAX_PARAM_LENGTH = 2048;

    public SqlLoggingProperties {
        slowThresholdMs = Math.max(0L, slowThresholdMs);
        maxSqlLength = Math.clamp(maxSqlLength, MIN_SQL_LENGTH, MAX_SQL_LENGTH);
        maxParamLength = Math.clamp(maxParamLength, MIN_PARAM_LENGTH, MAX_PARAM_LENGTH);
    }

    public static SqlLoggingProperties defaults() {
        return new SqlLoggingProperties(
                true,
                DEFAULT_SLOW_THRESHOLD_MS,
                true,
                DEFAULT_MAX_SQL_LENGTH,
                DEFAULT_MAX_PARAM_LENGTH);
    }
}

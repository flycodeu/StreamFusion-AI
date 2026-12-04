package com.streamfusion.platform.common.util;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** Shared Asia/Shanghai business time zone constants and null-safe conversions. */
public final class PlatformTime {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private PlatformTime() {}

    public static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZONE).toInstant();
    }

    public static LocalDateTime ofInstant(Instant value) {
        return value == null ? null : LocalDateTime.ofInstant(value, ZONE);
    }

    public static LocalDateTime now(Clock clock) {
        return LocalDateTime.ofInstant(clock.instant(), ZONE);
    }

    public static LocalDateTime nowMicros(Clock clock) {
        return now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    public static LocalDateTime nowMillis(Clock clock) {
        return now(clock).truncatedTo(ChronoUnit.MILLIS);
    }
}

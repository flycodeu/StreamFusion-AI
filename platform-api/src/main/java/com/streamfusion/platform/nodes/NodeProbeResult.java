package com.streamfusion.platform.nodes;

import java.time.LocalDateTime;

public record NodeProbeResult(
        boolean reachable,
        Integer httpStatus,
        String service,
        String mode,
        Long latencyMs,
        String message,
        LocalDateTime probedAt) {}

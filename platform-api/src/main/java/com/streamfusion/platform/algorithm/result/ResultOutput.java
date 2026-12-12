package com.streamfusion.platform.algorithm.result;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;

/** Limits a scene-owned JSON object before it becomes durable result data. */
public final class ResultOutput {
    private static final int MAX_BYTES = 8192;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_ITEMS = 64;

    private ResultOutput() {}

    public static boolean valid(JsonNode output) {
        var version = output.path("schemaVersion");
        var data = output.path("data");
        return output.isObject()
                && output.size() == 2
                && version.isIntegralNumber()
                && version.canConvertToInt()
                && version.intValue() >= 1
                && version.intValue() <= 65535
                && data.isObject()
                && !data.isEmpty()
                && bounded(data, 1)
                && output.toString().getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
    }

    private static boolean bounded(JsonNode value, int depth) {
        if (depth > MAX_DEPTH || value.size() > MAX_ITEMS) return false;
        for (var field : value.properties()) {
            String key = field.getKey();
            if (key.isEmpty() || key.codePointCount(0, key.length()) > 64) return false;
        }
        for (var child : value) {
            if (!bounded(child, depth + 1)) return false;
        }
        return !value.isFloatingPointNumber() || Double.isFinite(value.doubleValue());
    }
}

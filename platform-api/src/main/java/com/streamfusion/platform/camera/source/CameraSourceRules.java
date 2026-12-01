package com.streamfusion.platform.camera.source;

import com.streamfusion.platform.camera.source.dto.SecretWrite;
import com.streamfusion.platform.camera.source.entity.CameraEndpointEntity;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;

/** Configuration validation only. DNS resolution and RTSP requests are not performed on save. */
public final class CameraSourceRules {
    private CameraSourceRules() {}

    public static String text(String value, int max, boolean required) {
        if (value == null) {
            if (required) throw invalid();
            return null;
        }
        value = value.strip();
        if ((required && value.isEmpty())
                || value.codePointCount(0, value.length()) > max
                || value.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        return value;
    }

    public static String secret(SecretWrite input, String previous, int max, boolean allowClear) {
        if (input == null) {
            if (previous == null) throw invalid();
            return previous;
        }
        if (input.action() == null) throw invalid();
        return switch (input.action()) {
            case "KEEP" -> {
                if (input.value() != null || previous == null) throw invalid();
                yield previous;
            }
            case "CLEAR" -> {
                if (!allowClear || input.value() != null) throw invalid();
                yield "";
            }
            case "REPLACE" -> {
                String value = input.value();
                if (value == null
                        || (!allowClear && value.isEmpty())
                        || value.codePointCount(0, value.length()) > max
                        || value.codePoints().anyMatch(Character::isISOControl)) throw invalid();
                yield value;
            }
            default -> throw invalid();
        };
    }

    static boolean endpointEditable(
            CameraSourceEntity source,
            CameraEndpointEntity endpoint,
            boolean hasChannels,
            boolean hasBoundChannels) {
        if ("STREAM".equals(source.getConnectionCategory())) return false;
        return "RTSP".equals(source.getConnectionCategory())
                || (endpoint != null && "DEVICE_HTTP".equals(endpoint.getPurpose())
                        ? !hasBoundChannels
                        : !hasChannels);
    }

    public static BusinessException invalid() {
        return BusinessException.error(ErrorCode.VALIDATION_ERROR);
    }
}

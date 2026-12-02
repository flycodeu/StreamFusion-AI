package com.streamfusion.platform.camera.source;

import com.streamfusion.platform.camera.source.entity.CameraEndpointEntity;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import com.streamfusion.platform.common.crypto.SecretInputs;
import com.streamfusion.platform.common.crypto.SecretWrite;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;

/** Configuration validation only. DNS resolution and RTSP requests are not performed on save. */
public final class CameraSourceRules {
    private CameraSourceRules() {}

    public static String text(String value, int max, boolean required) {
        return SecretInputs.text(value, max, required);
    }

    public static String secret(SecretWrite input, String previous, int max, boolean allowClear) {
        return SecretInputs.secret(input, previous, max, allowClear);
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

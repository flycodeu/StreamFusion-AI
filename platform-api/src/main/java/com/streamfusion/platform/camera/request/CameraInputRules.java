package com.streamfusion.platform.camera.request;

import com.streamfusion.platform.camera.source.CameraSourceRules;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.validation.DecimalInput;

/** Shared input, bounded-collection and formatting rules; no persistence or authorization state. */
public final class CameraInputRules {
    private CameraInputRules() {}

    public static long id(String value) {
        return DecimalInput.id(value, "id");
    }

    public static long version(String value) {
        return DecimalInput.version(value, "version");
    }

    public static Long optionalId(String value) {
        return value == null ? null : id(value);
    }

    public static String str(Object value) {
        return value == null ? "" : value.toString();
    }

    public static String strOrNull(Object value) {
        return value == null ? null : value.toString();
    }

    public static String text(String value, int max, boolean required) {
        String s = CameraSourceRules.text(value, max, required);
        return s == null || s.isEmpty() ? null : s;
    }

    public static void pageBounds(int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw invalid();
    }

    public static void bounded(int count) {
        if (count > 10000) throw conflict();
    }

    public static BusinessException invalid() {
        return BusinessException.error(ErrorCode.VALIDATION_ERROR);
    }

    public static BusinessException conflict() {
        return BusinessException.error(ErrorCode.CONFLICT);
    }
}

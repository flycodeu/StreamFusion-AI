package com.streamfusion.platform.algorithm.catalog.service.impl;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.ValidationDetails;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.util.List;
import java.util.regex.Pattern;

final class CatalogRules {
    private CatalogRules() {}

    private static final Pattern CATEGORY_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");
    private static final Pattern SCENE_CODE = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    static BusinessException invalid(String field) {
        return BusinessException.error(
                ErrorCode.VALIDATION_ERROR,
                new ValidationDetails(List.of(ValidationDetails.FieldError.invalid(field))));
    }

    static String name(String value) {
        String name = value == null ? "" : value.strip();
        if (name.isEmpty() || length(name) > 64) throw invalid("name");
        return name;
    }

    static String code(String value) {
        if (value == null || !SCENE_CODE.matcher(value).matches()) throw invalid("scenarioCode");
        return value;
    }

    static String categoryCode(String value, String field) {
        if (value == null || !CATEGORY_CODE.matcher(value).matches()) throw invalid(field);
        return value;
    }

    static int length(String s) {
        return s.codePointCount(0, s.length());
    }

    static long id(String s) {
        return DecimalInput.id(s, "id");
    }

    static void expectVersion(String expected, String actual) {
        if (DecimalInput.version(expected, "version") != Long.parseLong(actual))
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
    }

    static long nextVersion(String current) {
        long old = Long.parseLong(current);
        if (old == Long.MAX_VALUE) throw BusinessException.error(ErrorCode.VERSION_EXHAUSTED);
        return old + 1;
    }
}

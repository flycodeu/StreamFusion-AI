package com.streamfusion.platform.common.crypto;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;

/** 公共配置文本与敏感写入动作的基础校验工具。 */
public final class SecretInputs {
    private SecretInputs() {}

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

    private static BusinessException invalid() {
        return BusinessException.error(ErrorCode.VALIDATION_ERROR);
    }
}

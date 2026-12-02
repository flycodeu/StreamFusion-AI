package com.streamfusion.platform.storage.web;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.storage.support.StorageRules;

public final class StorageHttpVersion {
    private StorageHttpVersion() {}

    public static long parse(String value) {
        if (value == null) throw BusinessException.error(ErrorCode.PRECONDITION_REQUIRED);
        if (!value.matches("\"[0-9]{1,19}\"")) throw StorageRules.invalid();
        try {
            return Long.parseLong(value.substring(1, value.length() - 1));
        } catch (NumberFormatException ex) {
            throw StorageRules.invalid();
        }
    }
}

package com.streamfusion.platform.common.crypto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 敏感字段写入动作载体；自定义脱敏 toString 防止密文或口令进入日志。 */
public record SecretWrite(
        @Schema(description = "KEEP、REPLACE或CLEAR") String action,
        @Schema(description = "仅REPLACE提供的秘密值，不返回旧值") String value) {
    @Override
    public String toString() {
        return "SecretWrite[redacted]";
    }
}

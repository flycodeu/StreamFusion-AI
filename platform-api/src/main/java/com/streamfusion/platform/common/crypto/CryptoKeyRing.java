package com.streamfusion.platform.common.crypto;

import java.util.Map;

/** 主密钥环只读接口，使公共加解密服务与具体业务配置类解耦。 */
public interface CryptoKeyRing {
    String getActiveKeyId();

    Map<String, String> getKeys();
}

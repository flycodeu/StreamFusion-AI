package com.streamfusion.platform.media.ingress.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;

/** 相机流媒体接入协议策略 SPI。 不同接入协议（CRTSP 主动推流、GB28181 等）各自封装在线验证与推流鉴权逻辑，主调度无需感知协议分支。 */
public interface IngressProtocolStrategy {
    String protocol();

    URI resolve(IngressResolveRequest request);

    boolean ownsApp(String appName);

    boolean authorizePublish(JsonNode hookPayload);
}

package com.streamfusion.platform.media.ingress.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.media.ingress.config.IngressProperties;
import com.streamfusion.platform.media.ingress.gateway.IngressZlmClient;
import com.streamfusion.platform.media.preview.PreviewFailure;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** CRTSP（相机主动 RTSP 推流）接入策略，负责推流在线校验与 sf_token 签名比对。 */
@Component
@RequiredArgsConstructor
public final class CrtspPushIngressStrategy implements IngressProtocolStrategy {
    private static final String APP = "sf_ingress";
    private final IngressProperties config;
    private final IngressZlmClient zlm;

    @Override
    public String protocol() {
        return "CRTSP";
    }

    @Override
    public URI resolve(IngressResolveRequest request) {
        String id = request.source().getPath().substring("/sf_ingress/".length());
        if (!config.getPublishTokens().containsKey(id))
            throw new PreviewFailure("PUSH_STREAM_NOT_CONFIGURED");
        var media =
                zlm.call(
                                request.runtime(),
                                "getMediaList",
                                Map.of(
                                        "vhost",
                                        "__defaultVhost__",
                                        "app",
                                        APP,
                                        "stream",
                                        id,
                                        "schema",
                                        "rtsp"),
                                request.deadline())
                        .path("data");
        if (!media.isArray() || media.isEmpty()) throw new PreviewFailure("PUSH_STREAM_NOT_ONLINE");
        return request.source();
    }

    @Override
    public boolean ownsApp(String appName) {
        return APP.equals(appName);
    }

    @Override
    public boolean authorizePublish(JsonNode value) {
        if (!"rtsp".equals(value.path("schema").asText())) return false;
        String id = value.path("stream").asText();
        String expected = config.getPublishTokens().get(id);
        String supplied = null;
        for (String pair : value.path("params").asText().split("&")) {
            if (pair.startsWith("sf_token=")) {
                if (supplied != null) return false;
                supplied = pair.substring(9);
            }
        }
        return expected != null
                && supplied != null
                && MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8));
    }
}

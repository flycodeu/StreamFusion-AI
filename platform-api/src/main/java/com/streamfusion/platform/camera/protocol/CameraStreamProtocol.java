package com.streamfusion.platform.camera.protocol;

import static com.streamfusion.platform.common.exception.BusinessException.error;
import static com.streamfusion.platform.common.exception.ErrorCode.VALIDATION_ERROR;

import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 相机流媒体协议枚举与各协议专用 URI 校验策略。 */
public enum CameraStreamProtocol {
    RTSP("已知 RTSP 地址", List.of("rtsp"), 554),
    RTMP("RTMP", List.of("rtmp"), 1935),
    FLV("HTTP-FLV", List.of("http", "https"), 80) {
        @Override
        protected void validateUri(URI uri) {
            if (!uri.getPath().toLowerCase(Locale.ROOT).endsWith(".flv"))
                throw error(VALIDATION_ERROR);
        }
    },
    HLS("HLS", List.of("http", "https"), 80) {
        @Override
        protected void validateUri(URI uri) {
            if (!uri.getPath().toLowerCase(Locale.ROOT).endsWith(".m3u8"))
                throw error(VALIDATION_ERROR);
        }
    },
    CRTSP("cRTSP（相机主动推流）", List.of("rtsp"), 554) {
        @Override
        protected void validateUri(URI uri) {
            if (!uri.getRawPath().matches("/sf_ingress/[a-f0-9]{32}")
                    || uri.getRawQuery() != null
                    || uri.getRawUserInfo() != null) throw error(VALIDATION_ERROR);
        }
    },
    GB28181("GB28181", List.of("gb28181"), 554) {
        @Override
        protected void validateUri(URI uri) {
            if (!uri.getRawPath().matches("/[0-9]{20}/[0-9]{20}")
                    || uri.getRawQuery() != null
                    || uri.getRawUserInfo() != null) throw error(VALIDATION_ERROR);
        }
    };

    private final String label;
    private final List<String> schemes;
    private final int defaultPort;

    CameraStreamProtocol(String label, List<String> schemes, int defaultPort) {
        this.label = label;
        this.schemes = schemes;
        this.defaultPort = defaultPort;
    }

    public String label() {
        return label;
    }

    public static boolean supports(String kind) {
        return kind != null && Arrays.stream(values()).anyMatch(p -> p.name().equals(kind));
    }

    public static boolean stream(String kind) {
        return supports(kind) && !"RTSP".equals(kind);
    }

    public static List<String> streamKinds() {
        return Arrays.stream(values())
                .filter(protocol -> protocol != RTSP)
                .map(Enum::name)
                .toList();
    }

    public static boolean ingress(String kind) {
        return "CRTSP".equals(kind) || "GB28181".equals(kind);
    }

    public boolean accepts(String scheme) {
        return scheme != null && schemes.contains(scheme.toLowerCase(Locale.ROOT));
    }

    public int port(URI uri) {
        return uri.getPort() >= 0
                ? uri.getPort()
                : switch (uri.getScheme().toLowerCase(Locale.ROOT)) {
                    case "https", "rtmps" -> 443;
                    default -> defaultPort;
                };
    }

    /** 各协议子类可按需覆写此方法，避免在公共解析逻辑中按协议类型分支判断。 */
    protected void validateUri(URI uri) {}

    public URI parse(String value) {
        try {
            if (value == null
                    || value.length() > 8192
                    || value.codePoints().anyMatch(Character::isISOControl))
                throw error(VALIDATION_ERROR);
            URI uri = URI.create(value.strip());
            if (!accepts(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getRawFragment() != null
                    || uri.getRawPath() == null
                    || !uri.getRawPath().startsWith("/")) throw error(VALIDATION_ERROR);
            CameraNetworkPolicy.port(port(uri));
            validateUri(uri);
            return uri;
        } catch (IllegalArgumentException ex) {
            throw error(VALIDATION_ERROR);
        }
    }
}

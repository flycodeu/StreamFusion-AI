package com.streamfusion.platform.camera.driver.spi;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.Map;
import java.util.function.Consumer;

/** 统一流地址定位与校验 SPI。 系统核心流程通过该接口与具体厂商/协议解耦，新增协议只需注册实现类即可，无需修改主链路分发逻辑。 */
public interface StreamLocatorAdapter {
    /** 巡检探针执行模式。 */
    enum ProbeMode {
        DEVICE_RTSP,
        DIRECT_RTSP,
        MEDIA_STREAM,
        UPSTREAM_PLATFORM
    }

    /** 目标探测端点（主机与端口）。 */
    record TargetEndpoint(String host, int port) {}

    String type();

    default java.util.List<String> types() {
        return java.util.List.of(type());
    }

    /** Resolve-only drivers supply metadata for the source form. */
    default CameraAdapterDescriptor descriptor(String kind) {
        return null;
    }

    default boolean acceptsEndpoint(String purpose) {
        return "VENDOR_HTTP".equals(purpose) || "DEVICE_HTTP".equals(purpose);
    }

    default boolean acceptsEndpointScheme(String locatorKind, String scheme) {
        return "http".equals(scheme) || "https".equals(scheme);
    }

    default ProbeMode probeMode() {
        return ProbeMode.DEVICE_RTSP;
    }

    default String missingEndpointReason() {
        return "LOCATOR_NOT_CONFIGURED";
    }

    default TargetEndpoint resolveTargetEndpoint(
            JsonNode config, TargetEndpoint sourceEndpoint, int defaultRtspPort) {
        return new TargetEndpoint(sourceEndpoint.host(), defaultRtspPort);
    }

    default String controlEndpointHost(TargetEndpoint sourceEndpoint, String validatedTargetHost) {
        return validatedTargetHost;
    }

    default boolean isEditable() {
        return false;
    }

    default boolean summaryRequiresConfig() {
        return false;
    }

    default void appendSummary(JsonNode config, boolean admin, Map<String, Object> summary) {}

    default boolean requiresLocatorPolicyCheck() {
        return false;
    }

    default void validateNetworkPolicy(JsonNode config, Consumer<String> hostValidator) {}

    default boolean requiresLiveResolution() {
        return false;
    }

    default void validateConfiguration(JsonNode config, CameraAccessContext context) {}

    default boolean forwardSourceCredentials() {
        return true;
    }

    /** True when the locator itself supplies the entire address used to open this stream. */
    default boolean hasIndependentAddress(JsonNode config) {
        return false;
    }

    URI resolve(String locatorKind, JsonNode config, CameraAccessContext context);
}

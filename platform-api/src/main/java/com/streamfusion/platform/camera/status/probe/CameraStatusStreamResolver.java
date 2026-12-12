package com.streamfusion.platform.camera.status.probe;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.driver.registry.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.driver.spi.PlatformStatusAdapter;
import com.streamfusion.platform.camera.driver.spi.StreamLocatorAdapter;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.protocol.CameraRtspUri;
import com.streamfusion.platform.camera.status.execution.CameraStatusWorker;
import java.net.URI;
import java.util.List;
import org.springframework.stereotype.Component;

/** Uses stored protocol locators; only the worker resolves ONVIF over the network. */
@Component
public class CameraStatusStreamResolver {
    private final StreamLocatorAdapterRegistry adapters;

    public CameraStatusStreamResolver(StreamLocatorAdapterRegistry adapters) {
        this.adapters = adapters;
    }

    public boolean supports(String kind) {
        return adapters.supports(kind);
    }

    public StreamLocatorAdapter.ProbeMode probeMode(String kind) {
        var mode = adapters.required(kind).probeMode();
        return mode == null ? StreamLocatorAdapter.ProbeMode.DEVICE_RTSP : mode;
    }

    public boolean acceptsEndpoint(String kind, String purpose) {
        return adapters.supports(kind) && adapters.required(kind).acceptsEndpoint(purpose);
    }

    public boolean acceptsEndpointScheme(String kind, String scheme) {
        return adapters.required(kind).acceptsEndpointScheme(kind, scheme);
    }

    boolean hasIndependentAddress(String kind, JsonNode config) {
        return adapters.required(kind).hasIndependentAddress(config);
    }

    public String missingEndpointReason(String kind) {
        if (!adapters.supports(kind)) return "LOCATOR_NOT_CONFIGURED";
        String reason = adapters.required(kind).missingEndpointReason();
        return reason == null ? "LOCATOR_NOT_CONFIGURED" : reason;
    }

    public StreamLocatorAdapter.TargetEndpoint resolveTargetEndpoint(
            String kind,
            JsonNode config,
            StreamLocatorAdapter.TargetEndpoint sourceEndpoint,
            int defaultRtspPort) {
        var endpoint =
                adapters.required(kind)
                        .resolveTargetEndpoint(config, sourceEndpoint, defaultRtspPort);
        return endpoint == null
                ? new StreamLocatorAdapter.TargetEndpoint(sourceEndpoint.host(), defaultRtspPort)
                : endpoint;
    }

    public String controlEndpointHost(
            String kind,
            StreamLocatorAdapter.TargetEndpoint sourceEndpoint,
            String validatedTargetHost) {
        String host =
                adapters.required(kind).controlEndpointHost(sourceEndpoint, validatedTargetHost);
        return host == null ? validatedTargetHost : host;
    }

    public boolean isMediaStream(String kind) {
        return adapters.supports(kind)
                && probeMode(kind) == StreamLocatorAdapter.ProbeMode.MEDIA_STREAM;
    }

    public boolean reportsUpstream(String kind) {
        return adapters.supports(kind) && adapters.required(kind) instanceof PlatformStatusAdapter;
    }

    public List<String> upstreamKinds() {
        return adapters.supportedKinds().stream().filter(this::reportsUpstream).toList();
    }

    public void validateConfiguration(
            CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        adapters.required(locator.getLocatorKind()).validateConfiguration(config, context);
    }

    public URI configuredUri(
            CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        String kind = locator.getLocatorKind();
        var adapter = adapters.required(kind);
        if (adapter.requiresLiveResolution()) {
            adapter.validateConfiguration(config, context);
            return CameraRtspUri.build(context, "/", null);
        }
        return adapter.resolve(kind, config, context);
    }

    public CameraStatusWorker.TargetResolver deferred(
            CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        String kind = locator.getLocatorKind();
        var adapter = adapters.required(kind);
        if (!adapter.requiresLiveResolution()) return null;
        return (deadline, checkActive) -> {
            checkActive.run();
            var execution =
                    new CameraAccessContext(
                            context.endpoint(),
                            context.networkPolicyKey(),
                            context.username(),
                            context.password(),
                            context.rtspPort(),
                            checkActive,
                            deadline);
            URI uri;
            try {
                uri = adapter.resolve(kind, config, execution);
                validateRtsp(uri);
            } catch (CameraAdapterException ex) {
                throw new CameraAdapterException(resolutionReason(ex.reasonCode()));
            }
            checkActive.run();
            return new RtspDescribeProbe.Target(
                    uri,
                    context.networkPolicyKey(),
                    context.username(),
                    context.password(),
                    context.checkAuthorization());
        };
    }

    public static void validateRtsp(URI uri) {
        if (uri == null
                || !"rtsp".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null
                || uri.toASCIIString().length() > 8192
                || uri.getPort() == 0
                || uri.getPort() > 65535) throw new CameraAdapterException("LOCATOR_INVALID");
    }

    private static String resolutionReason(String reason) {
        return switch (reason == null ? "" : reason) {
            case "AUTHENTICATION_FAILED" -> "STREAM_URI_AUTH_REJECTED";
            case "CONNECTION_TIMEOUT", "DISCOVERY_TIMEOUT" -> "STREAM_URI_TIMEOUT";
            case "DESTINATION_REJECTED", "CREDENTIAL_ORIGIN_REJECTED" -> "NETWORK_BLOCKED";
            case "INVALID_STREAM_URI", "LOCATOR_INVALID" -> "STREAM_URI_INVALID";
            case "ACTOR_REVOKED",
                    "CONFIGURATION_CHANGED",
                    "CONFIGURATION_UNAVAILABLE",
                    "TARGET_DELETED",
                    "CHECK_INTERRUPTED",
                    "CHECK_NO_LONGER_ACTIVE",
                    "CHECK_EXPIRED",
                    "SESSION_STORE_UNAVAILABLE",
                    "CANCELLED",
                    "STREAM_URI_TIMEOUT" ->
                    reason;
            default -> "STREAM_URI_UNAVAILABLE";
        };
    }
}

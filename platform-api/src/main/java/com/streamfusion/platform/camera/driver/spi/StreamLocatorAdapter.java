package com.streamfusion.platform.camera.driver.spi;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;

/** Resolves a stored protocol identity on demand; the URI is internal and never persisted. */
public interface StreamLocatorAdapter {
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

    default boolean requiresLiveResolution() {
        return false;
    }

    default void validateConfiguration(JsonNode config, CameraAccessContext context) {}

    default boolean forwardSourceCredentials() {
        return true;
    }

    URI resolve(String locatorKind, JsonNode config, CameraAccessContext context);
}

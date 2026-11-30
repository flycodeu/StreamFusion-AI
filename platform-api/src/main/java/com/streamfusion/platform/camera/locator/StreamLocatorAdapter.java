package com.streamfusion.platform.camera.locator;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterDescriptor;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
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

    URI resolve(CameraLocatorEntity locator, JsonNode config, CameraAccessContext context);
}

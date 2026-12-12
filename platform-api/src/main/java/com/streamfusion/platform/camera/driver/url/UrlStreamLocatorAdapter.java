package com.streamfusion.platform.camera.driver.url;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterDescriptor;
import com.streamfusion.platform.camera.driver.spi.StreamLocatorAdapter;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import java.net.URI;
import java.util.List;
import org.springframework.stereotype.Component;

/** Resolves immutable URL configuration; no network calls on read-only status queries. */
@Component
public final class UrlStreamLocatorAdapter implements StreamLocatorAdapter {
    public String type() {
        return "RTMP";
    }

    public List<String> types() {
        return CameraStreamProtocol.streamKinds();
    }

    @Override
    public CameraAdapterDescriptor descriptor(String kind) {
        var protocol = CameraStreamProtocol.valueOf(kind);
        return new CameraAdapterDescriptor(
                kind, protocol.label(), "STREAM", "STREAM_URL", false, 100, false, "", "STREAM");
    }

    @Override
    public boolean acceptsEndpoint(String purpose) {
        return "STREAM".equals(purpose);
    }

    @Override
    public boolean acceptsEndpointScheme(String locatorKind, String scheme) {
        return CameraStreamProtocol.valueOf(locatorKind).accepts(scheme);
    }

    @Override
    public ProbeMode probeMode() {
        return ProbeMode.MEDIA_STREAM;
    }

    @Override
    public boolean isEditable() {
        return true;
    }

    @Override
    public boolean hasIndependentAddress(JsonNode config) {
        return true;
    }

    public URI resolve(String locatorKind, JsonNode config, CameraAccessContext context) {
        return CameraStreamProtocol.valueOf(locatorKind).parse(config.path("uri").asText());
    }
}

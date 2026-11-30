package com.streamfusion.platform.camera.locator;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterDescriptor;
import com.streamfusion.platform.camera.access.adapter.CameraStreamProtocol;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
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

    public URI resolve(CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        return CameraStreamProtocol.valueOf(locator.getLocatorKind())
                .parse(config.path("uri").asText());
    }
}

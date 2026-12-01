package com.streamfusion.platform.camera.driver.hikvision;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.StreamLocatorAdapter;
import java.net.URI;
import org.springframework.stereotype.Component;

@Component
public class HikvisionStreamLocatorAdapter implements StreamLocatorAdapter {
    @Override
    public String type() {
        return "HIKVISION";
    }

    @Override
    public void validateConfiguration(JsonNode config, CameraAccessContext context) {
        resolve(null, config, context);
    }

    @Override
    public URI resolve(String locatorKind, JsonNode config, CameraAccessContext context) {
        return HikvisionRtsp.uri(context, config.path("profileToken").textValue());
    }
}

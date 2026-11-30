package com.streamfusion.platform.camera.driver.hikvision;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.locator.StreamLocatorAdapter;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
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
    public URI resolve(CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        return HikvisionRtsp.uri(context, config.path("profileToken").textValue());
    }
}

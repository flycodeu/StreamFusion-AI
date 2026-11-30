package com.streamfusion.platform.camera.driver.dahua;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.locator.StreamLocatorAdapter;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
import java.net.URI;
import org.springframework.stereotype.Component;

@Component
public class DahuaStreamLocatorAdapter implements StreamLocatorAdapter {
    @Override
    public String type() {
        return "DAHUA";
    }

    @Override
    public void validateConfiguration(JsonNode config, CameraAccessContext context) {
        resolve(null, config, context);
    }

    @Override
    public URI resolve(CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        var channel = config.path("channelKey");
        var stream = config.path("streamType");
        if (!channel.isTextual() || !stream.isIntegralNumber() || !stream.canConvertToInt())
            throw new CameraAdapterException("LOCATOR_INVALID");
        return DahuaRtsp.uri(
                context,
                DahuaRtsp.channelIndex(channel.textValue(), "LOCATOR_INVALID"),
                stream.intValue());
    }
}

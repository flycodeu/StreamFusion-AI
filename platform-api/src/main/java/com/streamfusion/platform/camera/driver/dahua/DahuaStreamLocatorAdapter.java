package com.streamfusion.platform.camera.driver.dahua;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.driver.spi.StreamLocatorAdapter;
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
    public URI resolve(String locatorKind, JsonNode config, CameraAccessContext context) {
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

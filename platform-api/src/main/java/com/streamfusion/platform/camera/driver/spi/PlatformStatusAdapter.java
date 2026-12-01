package com.streamfusion.platform.camera.driver.spi;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/** Upstream platform observations are independent of the media stream. */
public interface PlatformStatusAdapter {
    int MAX_BATCH_SIZE = 100;

    record Observation(Integer online, String reasonCode) {}

    String statusResource(JsonNode configuration);

    Map<String, Observation> observe(
            CameraAccessContext context, List<String> resources, boolean batch);
}

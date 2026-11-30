package com.streamfusion.platform.camera.locator;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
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

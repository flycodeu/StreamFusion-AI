package com.streamfusion.platform.camera.locator;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.access.adapter.CameraHttpTransport;
import com.streamfusion.platform.camera.access.adapter.HikPlatformApi;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class HikPlatformStreamLocatorAdapter
        implements StreamLocatorAdapter, PlatformStatusAdapter {
    private final HikPlatformApi api;
    private final CameraHttpTransport transport;

    @Override
    public String type() {
        return "HIK_PLATFORM";
    }

    @Override
    public boolean acceptsEndpoint(String purpose) {
        return "PLATFORM_HTTP".equals(purpose);
    }

    @Override
    public URI resolve(CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        String code = statusResource(config);
        int streamType = streamType(config);
        var data =
                api.post(
                        context,
                        "/artemis/api/video/v2/cameras/previewURLs",
                        Map.of(
                                "cameraIndexCode",
                                code,
                                "streamType",
                                streamType,
                                "protocol",
                                "rtsp",
                                "transmode",
                                1,
                                "streamform",
                                "rtp"));
        String address = data.path("url").textValue();
        if (address == null || address.isBlank())
            throw new CameraAdapterException("LOCATOR_INVALID");
        return transport.streamUri(context, address);
    }

    @Override
    public void validateConfiguration(JsonNode config, CameraAccessContext context) {
        statusResource(config);
        streamType(config);
    }

    private static int streamType(JsonNode config) {
        var value = config.path("streamType");
        if (!value.isIntegralNumber()
                || !value.canConvertToInt()
                || (value.intValue() != 0 && value.intValue() != 1))
            throw new CameraAdapterException("LOCATOR_INVALID");
        return value.intValue();
    }

    @Override
    public boolean forwardSourceCredentials() {
        return false;
    }

    @Override
    public String statusResource(JsonNode config) {
        String code = config.path("channelKey").textValue();
        HikPlatformApi.requireCode(code);
        return code;
    }

    @Override
    public Map<String, Observation> observe(
            CameraAccessContext context, List<String> resources, boolean batch) {
        if (!batch) {
            String resource = resources.getFirst();
            return Map.of(resource, new Observation(api.online(context, resource), null));
        }
        var result = new LinkedHashMap<String, Observation>();
        api.onlineBatch(context, resources)
                .forEach(
                        (key, status) ->
                                result.put(
                                        key, new Observation(status.value(), status.reasonCode())));
        return Map.copyOf(result);
    }
}

package com.streamfusion.platform.camera.driver.hikplatform;

import static com.streamfusion.platform.common.exception.BusinessException.error;
import static com.streamfusion.platform.common.exception.ErrorCode.VALIDATION_ERROR;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.camera.access.catalog.CameraCatalogSupport;
import com.streamfusion.platform.camera.driver.spi.CameraAccessCatalog;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterDescriptor;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.driver.spi.CameraPlatformAccessAdapter;
import com.streamfusion.platform.camera.driver.spi.CameraProfileEvidence;
import com.streamfusion.platform.camera.transport.http.CameraHttpTransport;
import com.streamfusion.platform.camera.transport.http.CameraXml;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** ISC/Artemis resource v2 camera/search; not a universal HikCentral/iVMS/Hik-Connect adapter. */
@Component
public class HikPlatformCameraAccessAdapter implements CameraPlatformAccessAdapter {
    private static final String PATH = "/artemis/api/resource/v2/camera/search";
    private final CameraHttpTransport transport;
    private final ObjectMapper json;
    private final HikPlatformApi api;

    public HikPlatformCameraAccessAdapter(
            CameraHttpTransport transport, ObjectMapper json, HikPlatformApi api) {
        this.transport = transport;
        this.json = json;
        this.api = api;
    }

    @Override
    public String type() {
        return "HIK_PLATFORM";
    }

    @Override
    public CameraProfileEvidence profileEvidence() {
        return CameraProfileEvidence.DIRECTORY_HINTS;
    }

    @Override
    public String apiFamily() {
        return "Artemis 资源 API v2";
    }

    @Override
    public Map<String, Object> locatorConfiguration(
            String channelKey, CameraAccessCatalog.Locator locator) {
        return CameraCatalogSupport.streamLocator(channelKey, locator);
    }

    @Override
    public void validateRegionCode(String code) {
        HikPlatformApi.requireCode(code);
    }

    @Override
    public Regions regions(CameraAccessContext context, String parentCode, int page, int size) {
        if (parentCode == null) {
            if (page != 1) throw error(VALIDATION_ERROR);
            return new Regions(List.of(region(api.root(context))), 1, 1, size);
        }
        var result = api.regions(context, parentCode, page, size);
        var items = new ArrayList<Region>();
        var list = result.path("list");
        if (list.isArray()) {
            for (var value : list) items.add(region(value));
        }
        return new Regions(items, result.path("total").asLong(), page, size);
    }

    private static Region region(JsonNode value) {
        String code = value.path("indexCode").asText();
        HikPlatformApi.requireCode(code);
        String name = value.path("name").asText();
        if (name.isBlank()) name = value.path("regionName").asText();
        if (name.isBlank() || name.length() > 512)
            throw new CameraAdapterException("INVALID_PROTOCOL_RESPONSE");
        return new Region(code, value.path("parentIndexCode").asText(null), name);
    }

    @Override
    public CameraAdapterDescriptor descriptor() {
        return new CameraAdapterDescriptor(
                type(),
                "海康 ISC / Artemis",
                "PLATFORM",
                "PLATFORM_APPKEY",
                false,
                40,
                true,
                "/artemis",
                "PLATFORM_HTTP");
    }

    @Override
    public CameraAccessCatalog discover(CameraAccessContext context) {
        var session = transport.open(context);
        var channels = new ArrayList<CameraAccessCatalog.Channel>();
        var identities = new LinkedHashSet<String>();
        var warnings = new LinkedHashSet<String>();
        int page = context.pageNumber(), size = context.pageSize();
        byte[] request;
        try {
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("pageNo", page);
            body.put("pageSize", size);
            if (context.regionIndexCode() != null) {
                HikPlatformApi.requireCode(context.regionIndexCode());
                body.put("regionIndexCodes", List.of(context.regionIndexCode()));
                body.put("isSubRegion", context.includeSubRegions());
            }
            request = json.writeValueAsBytes(body);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("Cannot encode platform query");
        }
        JsonNode response;
        try {
            response =
                    json.readTree(
                            session.post(
                                    context.endpoint().resolve(PATH),
                                    request,
                                    "application/json",
                                    HikPlatformApi.signedHeaders(
                                            context.username(),
                                            context.password(),
                                            PATH,
                                            String.valueOf(Instant.now().toEpochMilli()),
                                            UUID.randomUUID().toString()),
                                    false));
        } catch (java.io.IOException ex) {
            throw new CameraAdapterException("INVALID_JSON_RESPONSE");
        }
        if (response == null || !"0".equals(response.path("code").asText()))
            throw new CameraAdapterException("PLATFORM_API_REJECTED");
        var data = response.path("data");
        var entries = data.path("list");
        var totalNode = data.path("total");
        if (!totalNode.isIntegralNumber() || !totalNode.canConvertToLong())
            throw new CameraAdapterException("INVALID_PROTOCOL_RESPONSE");
        long total = totalNode.asLong();
        boolean emptyNullList = (entries.isMissingNode() || entries.isNull()) && total == 0;
        if (total < 0 || (!emptyNullList && (!entries.isArray() || entries.size() > size)))
            throw new CameraAdapterException("INVALID_PROTOCOL_RESPONSE");
        if (entries.isArray()) {
            for (JsonNode entry : entries) {
                String id = text(entry, "cameraIndexCode");
                if (id == null) id = text(entry, "indexCode");
                if (id == null || id.length() > 512 || !identities.add(id))
                    throw new CameraAdapterException("INVALID_CHANNEL_IDENTITY");
                String name = text(entry, "cameraName");
                if (name == null) name = text(entry, "name");
                // Declare one preview target; no codec or availability is inferred from the
                // directory.
                String deviceKey = text(entry, "encodeDevIndexCode");
                if (deviceKey == null) deviceKey = text(entry, "encodeDeviceIndexCode");
                if (deviceKey != null && deviceKey.length() > 512)
                    throw new CameraAdapterException("INVALID_DEVICE_IDENTITY");
                var device =
                        deviceKey == null
                                ? null
                                : new CameraAccessCatalog.Device(
                                        deviceKey,
                                        text(entry, "encodeDevName"),
                                        null,
                                        null,
                                        null,
                                        null);
                var profile =
                        new CameraAccessCatalog.Profile(
                                "platform-main",
                                "平台主码流",
                                "MAIN",
                                null,
                                null,
                                null,
                                null,
                                null,
                                new CameraAccessCatalog.Locator(type(), null, id, 0));
                channels.add(
                        new CameraAccessCatalog.Channel(id, name, List.of(profile), false, device));
            }
        }
        boolean hasMore = (long) page * size < total;
        if (hasMore && channels.isEmpty()) warnings.add("DIRECTORY_INCOMPLETE");
        return new CameraAccessCatalog(
                type(),
                null,
                channels,
                warnings.isEmpty(),
                List.copyOf(warnings),
                new CameraAccessCatalog.Page(page, size, total, hasMore));
    }

    private String text(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isTextual() ? CameraXml.clean(value.asText()) : null;
    }
}

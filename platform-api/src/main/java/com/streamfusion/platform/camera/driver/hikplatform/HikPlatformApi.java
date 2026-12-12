package com.streamfusion.platform.camera.driver.hikplatform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.transport.http.CameraHttpTransport;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Shared Artemis transport. Platform errors never become empty successful directories. */
@Component
public class HikPlatformApi {
    private static final Logger LOG = LoggerFactory.getLogger(HikPlatformApi.class);
    public static final int STATUS_BATCH_SIZE = 100;
    private final CameraHttpTransport transport;
    private final ObjectMapper json;

    public HikPlatformApi(CameraHttpTransport transport, ObjectMapper json) {
        this.transport = transport;
        this.json = json;
    }

    public JsonNode post(CameraAccessContext context, String path, Object body) {
        context.checkAuthorization().run();
        try {
            var response =
                    json.readTree(
                            transport
                                    .open(context)
                                    .post(
                                            context.endpoint().resolve(path),
                                            json.writeValueAsBytes(body),
                                            "application/json",
                                            signedHeaders(
                                                    context.username(),
                                                    context.password(),
                                                    path,
                                                    Long.toString(Instant.now().toEpochMilli()),
                                                    UUID.randomUUID().toString()),
                                            false));
            context.checkAuthorization().run();
            if (response == null || !"0".equals(response.path("code").asText())) {
                String code = response == null ? "null" : safeCode(response.path("code").asText());
                LOG.warn("Hikvision platform API rejected path={} code={}", path, code);
                throw new CameraAdapterException("PLATFORM_API_REJECTED");
            }
            if (response.path("data").isMissingNode() || response.path("data").isNull())
                throw new CameraAdapterException("INVALID_PROTOCOL_RESPONSE");
            return response.path("data");
        } catch (java.io.IOException ex) {
            throw new CameraAdapterException("INVALID_JSON_RESPONSE");
        }
    }

    public JsonNode root(CameraAccessContext context) {
        return post(context, "/artemis/api/resource/v1/regions/root", Map.of("treeCode", "0"));
    }

    public JsonNode regions(CameraAccessContext context, String parent, int page, int size) {
        requirePage(page, size);
        requireCode(parent);
        return page(
                post(
                        context,
                        "/artemis/api/irds/v2/region/nodesByParams",
                        Map.of(
                                "parentIndexCodes",
                                List.of(parent),
                                "isSubRegion",
                                false,
                                "resourceType",
                                "region",
                                "pageNo",
                                page,
                                "pageSize",
                                size,
                                "cascadeFlag",
                                0)),
                size);
    }

    public JsonNode cameras(
            CameraAccessContext context, String region, boolean descendants, int page, int size) {
        requirePage(page, size);
        requireCode(region);
        return page(
                post(
                        context,
                        "/artemis/api/resource/v2/camera/search",
                        Map.of(
                                "regionIndexCodes",
                                List.of(region),
                                "isSubRegion",
                                descendants,
                                "pageNo",
                                page,
                                "pageSize",
                                size)),
                size);
    }

    public int online(CameraAccessContext context, String cameraCode) {
        var result = onlineBatch(context, List.of(cameraCode)).get(cameraCode);
        if (result.value() == null) throw new CameraAdapterException(result.reasonCode());
        return result.value();
    }

    public record OnlineStatus(Integer value, String reasonCode) {}

    /** One bounded request; missing/unknown entries never become offline facts. */
    public Map<String, OnlineStatus> onlineBatch(CameraAccessContext context, List<String> codes) {
        if (codes == null || codes.isEmpty() || codes.size() > STATUS_BATCH_SIZE)
            throw new CameraAdapterException("PLATFORM_STATUS_BATCH_INVALID");
        codes.forEach(HikPlatformApi::requireCode);
        if (new HashSet<>(codes).size() != codes.size())
            throw new CameraAdapterException("PLATFORM_STATUS_BATCH_INVALID");
        var data =
                page(
                        post(
                                context,
                                "/artemis/api/nms/v1/online/camera/get",
                                Map.of("indexCodes", codes, "pageNo", 1, "pageSize", codes.size())),
                        codes.size());
        var results = new LinkedHashMap<String, OnlineStatus>();
        codes.forEach(code -> results.put(code, new OnlineStatus(null, "PLATFORM_STATUS_MISSING")));
        var seen = new HashSet<String>();
        var list = data.path("list");
        if (list.isArray()) {
            for (var item : list) {
                String code = item.path("indexCode").asText("");
                String alternative = item.path("cameraIndexCode").asText("");
                if (code.isEmpty()) code = alternative;
                if (!alternative.isEmpty() && !code.equals(alternative))
                    throw new CameraAdapterException("INVALID_PROTOCOL_RESPONSE");
                if (!results.containsKey(code)) continue;
                if (!seen.add(code)) {
                    results.put(code, new OnlineStatus(null, "PLATFORM_STATUS_UNKNOWN"));
                    continue;
                }
                var value = item.path("online");
                Integer online = null;
                if (value.isIntegralNumber()
                        && value.canConvertToInt()
                        && (value.intValue() == 0 || value.intValue() == 1))
                    online = value.intValue();
                if (value.isTextual()
                        && ("0".equals(value.textValue()) || "1".equals(value.textValue())))
                    online = Integer.parseInt(value.textValue());
                results.put(
                        code,
                        new OnlineStatus(
                                online, online == null ? "PLATFORM_STATUS_UNKNOWN" : null));
            }
        }
        return Map.copyOf(results);
    }

    private static JsonNode page(JsonNode data, int size) {
        var total = data.path("total");
        if (!total.isIntegralNumber() || !total.canConvertToLong() || total.asLong() < 0)
            throw new CameraAdapterException("INVALID_PROTOCOL_RESPONSE");
        var list = data.path("list");
        boolean emptyNullList = (list.isMissingNode() || list.isNull()) && total.asLong() == 0;
        if (!emptyNullList && (!list.isArray() || list.size() > size))
            throw new CameraAdapterException("INVALID_PROTOCOL_RESPONSE");
        return data;
    }

    private static String safeCode(String raw) {
        if (raw == null || raw.isBlank()) return "-";
        String cleaned = raw.replaceAll("[^A-Za-z0-9_.-]", "");
        return cleaned.isEmpty() ? "-" : cleaned.substring(0, Math.min(32, cleaned.length()));
    }

    public static void requireCode(String code) {
        if (code == null
                || code.isBlank()
                || code.length() > 512
                || code.chars().anyMatch(Character::isISOControl))
            throw new CameraAdapterException("INVALID_CHANNEL_IDENTITY");
    }

    private static void requirePage(int page, int size) {
        if (page < 1 || page > 100000 || size < 1 || size > 100)
            throw new CameraAdapterException("DISCOVERY_LIMIT_EXCEEDED");
    }

    static Map<String, String> signedHeaders(
            String appKey, String appSecret, String path, String timestamp, String nonce) {
        if (appKey == null || appKey.isBlank() || appSecret == null || appSecret.isBlank())
            throw new CameraAdapterException("AUTHENTICATION_FAILED");
        TreeMap<String, String> signed = new TreeMap<>();
        signed.put("x-ca-key", appKey);
        signed.put("x-ca-nonce", nonce);
        signed.put("x-ca-timestamp", timestamp);
        // Matches Artemis SDK: absent Content-MD5 and Date contribute no lines.
        StringBuilder canonical = new StringBuilder("POST\n*/*\napplication/json\n");
        signed.forEach(
                (key, value) -> canonical.append(key).append(':').append(value).append('\n'));
        canonical.append(path);
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            Map<String, String> headers = new TreeMap<>(signed);
            headers.put(
                    "x-ca-signature",
                    Base64.getEncoder()
                            .encodeToString(
                                    hmac.doFinal(
                                            canonical
                                                    .toString()
                                                    .getBytes(StandardCharsets.UTF_8))));
            headers.put("x-ca-signature-headers", String.join(",", signed.keySet()));
            headers.put("Accept", "*/*");
            return headers;
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("Required signature algorithm unavailable");
        }
    }
}

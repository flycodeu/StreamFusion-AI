package com.streamfusion.platform.camera.locator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.camera.access.service.CameraConnectionRules;
import com.streamfusion.platform.camera.driver.rtsp.RtspStreamLocatorAdapter;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.common.exception.BusinessException;

/** The database envelope binds the configuration to its source, profile and driver. */
public final class CameraLocatorConfiguration {
    private CameraLocatorConfiguration() {}

    public static boolean stored(CameraLocatorEntity row) {
        return row != null
                && row.getConfigCiphertext() != null
                && row.getConfigCiphertext().length > 0
                && row.getConfigNonce() != null
                && row.getConfigNonce().length == 12
                && row.getConfigTag() != null
                && row.getConfigTag().length == 16
                && row.getConfigKeyId() != null
                && !row.getConfigKeyId().isBlank();
    }

    public static JsonNode read(CameraCryptoService crypto, CameraLocatorEntity row) {
        return read(crypto, row, row == null ? null : row.getExternalProfileKey());
    }

    public static JsonNode read(
            CameraCryptoService crypto, CameraLocatorEntity row, String externalProfileKey) {
        if (!stored(row)) throw new CameraAdapterException("LOCATOR_NOT_CONFIGURED");
        try {
            var config =
                    crypto.decrypt(
                            aad(row),
                            new CameraCryptoService.Envelope(
                                    row.getConfigKeyId(),
                                    row.getConfigNonce(),
                                    row.getConfigCiphertext(),
                                    row.getConfigTag()));
            // Older URL imports duplicated the source authority. The import key identifies the
            // original URL even after the source has moved; an edited URL is a separate target.
            if ("RTSP".equals(row.getLocatorKind())
                    && externalProfileKey != null
                    && externalProfileKey.startsWith("rtsp-profile:")
                    && legacyExplicit(config)) {
                var rtsp = RtspStreamLocatorAdapter.configuration(config);
                String host = rtsp.host().contains(":") ? "[" + rtsp.host() + "]" : rtsp.host();
                String url =
                        "rtsp://"
                                + host
                                + ":"
                                + rtsp.port()
                                + rtsp.encodedPath()
                                + (rtsp.rawQuery().isEmpty() ? "" : "?" + rtsp.rawQuery());
                if (externalProfileKey.equals(CameraConnectionRules.streamProfileKey(url))
                        || rtsp.rawQuery().isEmpty()
                                && externalProfileKey.equals(
                                        CameraConnectionRules.streamProfileKey(url + "?")))
                    inheritEndpoint(config);
            }
            return config;
        } catch (BusinessException ex) {
            throw new CameraAdapterException("LOCATOR_DECRYPT_FAILED");
        }
    }

    public static boolean legacyExplicit(JsonNode config) {
        return "EXPLICIT".equals(config.path("hostMode").asText()) && !config.has("fixedEndpoint");
    }

    public static void inheritEndpoint(JsonNode config) {
        var object = (ObjectNode) config;
        object.put("hostMode", "SOURCE");
        object.remove("host");
        object.remove("port");
    }

    public static void write(CameraCryptoService crypto, CameraLocatorEntity row, Object value) {
        var envelope = crypto.encrypt(aad(row), value, 16000);
        row.setConfigCiphertext(envelope.ciphertext());
        row.setConfigNonce(envelope.nonce());
        row.setConfigTag(envelope.tag());
        row.setConfigKeyId(envelope.keyId());
    }

    private static String aad(CameraLocatorEntity row) {
        return "camera_profile_locator/"
                + row.getSourceId()
                + "/"
                + row.getProfileId()
                + "/"
                + row.getLocatorKind();
    }
}

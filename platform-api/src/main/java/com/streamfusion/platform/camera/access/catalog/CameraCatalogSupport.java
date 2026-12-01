package com.streamfusion.platform.camera.access.catalog;

import static com.streamfusion.platform.common.exception.BusinessException.error;
import static com.streamfusion.platform.common.exception.ErrorCode.VALIDATION_ERROR;

import com.streamfusion.platform.camera.driver.spi.CameraAccessCatalog;
import com.streamfusion.platform.camera.transport.http.CameraRequestAuthentication;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class CameraCatalogSupport {
    private CameraCatalogSupport() {}

    public static Map<String, Object> tokenLocator(CameraAccessCatalog.Locator locator) {
        return Map.of("profileToken", opaque(locator.profileToken()));
    }

    public static Map<String, Object> streamLocator(
            String channelKey, CameraAccessCatalog.Locator locator) {
        if (locator.streamType() == null || locator.streamType() < 0 || locator.streamType() > 255)
            throw error(VALIDATION_ERROR);
        var config = new LinkedHashMap<String, Object>();
        config.put("streamType", locator.streamType());
        config.put("channelKey", opaque(channelKey));
        return config;
    }

    private static String opaque(String value) {
        if (value == null
                || value.isEmpty()
                || value.codePointCount(0, value.length()) > 512
                || value.codePoints().anyMatch(Character::isISOControl))
            throw error(VALIDATION_ERROR);
        return value;
    }

    public static CameraAccessCatalog.Device device(
            String name,
            String manufacturer,
            String model,
            String firmware,
            String serial,
            Set<String> warnings) {
        String key;
        if (serial == null || serial.isBlank()) {
            key = "source-local-device:identity-unknown";
            warnings.add("DEVICE_IDENTITY_UNVERIFIED");
        } else {
            key =
                    "serial:"
                            + CameraRequestAuthentication.hash(
                                    "SHA-256", serial, StandardCharsets.UTF_8);
        }
        return new CameraAccessCatalog.Device(key, name, manufacturer, model, firmware, serial);
    }
}

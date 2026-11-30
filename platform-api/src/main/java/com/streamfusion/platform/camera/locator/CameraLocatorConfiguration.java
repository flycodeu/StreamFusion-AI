package com.streamfusion.platform.camera.locator;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.service.CameraCryptoService;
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
        if (!stored(row)) throw new CameraAdapterException("LOCATOR_NOT_CONFIGURED");
        try {
            return crypto.decrypt(
                    aad(row),
                    new CameraCryptoService.Envelope(
                            row.getConfigKeyId(),
                            row.getConfigNonce(),
                            row.getConfigCiphertext(),
                            row.getConfigTag()));
        } catch (BusinessException ex) {
            throw new CameraAdapterException("LOCATOR_DECRYPT_FAILED");
        }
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

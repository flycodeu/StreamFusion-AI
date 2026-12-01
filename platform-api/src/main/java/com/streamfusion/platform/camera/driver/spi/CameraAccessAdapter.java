package com.streamfusion.platform.camera.driver.spi;

import static com.streamfusion.platform.common.exception.BusinessException.error;
import static com.streamfusion.platform.common.exception.ErrorCode.VALIDATION_ERROR;

import java.util.Map;

/** Read-only protocol discovery. Persistence and authorization belong to the caller. */
public interface CameraAccessAdapter {
    String type();

    CameraAdapterDescriptor descriptor();

    CameraAccessCatalog discover(CameraAccessContext context);

    default CameraProfileEvidence profileEvidence() {
        return CameraProfileEvidence.DEVICE_CATALOG;
    }

    /** Persistent protocol fields; stable channel/profile identity is added by the caller. */
    default Map<String, Object> locatorConfiguration(
            String channelKey, CameraAccessCatalog.Locator locator) {
        throw error(VALIDATION_ERROR);
    }

    /** Device credentials are optional, but a username/password pair is indivisible. */
    default void validateCredentials(String username, String password) {
        if ((username == null) != (password == null)) throw error(VALIDATION_ERROR);
    }
}

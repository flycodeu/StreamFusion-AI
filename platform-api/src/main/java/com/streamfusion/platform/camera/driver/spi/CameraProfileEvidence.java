package com.streamfusion.platform.camera.driver.spi;

/** How discovery or a direct stream supplies the initial saved profile metadata. */
public enum CameraProfileEvidence {
    DEVICE_CATALOG(true, true, true),
    DIRECTORY_HINTS(false, false, true),
    MANUAL_STREAM(true, false, false);

    private final boolean reportsUsage;
    private final boolean observedParametersOnCreate;
    private final boolean refreshesParameters;

    CameraProfileEvidence(
            boolean reportsUsage, boolean observedParametersOnCreate, boolean refreshesParameters) {
        this.reportsUsage = reportsUsage;
        this.observedParametersOnCreate = observedParametersOnCreate;
        this.refreshesParameters = refreshesParameters;
    }

    public String usageOrigin(String usage) {
        return reportsUsage && !"UNKNOWN".equals(usage) ? "DEVICE_REPORTED" : "UNKNOWN";
    }

    public boolean observedParametersOnCreate() {
        return observedParametersOnCreate;
    }

    public boolean refreshesParameters() {
        return refreshesParameters;
    }
}

package com.streamfusion.platform.camera.driver.spi;

/** The registered implementation owns its UI category and supported control operations. */
public record CameraAdapterDescriptor(
        String type,
        String label,
        String category,
        String inputKind,
        boolean autoDetect,
        int autoOrder,
        boolean paged,
        String endpointPath,
        String endpointPurpose,
        boolean discover,
        boolean resolve,
        boolean status) {
    public CameraAdapterDescriptor(
            String type,
            String label,
            String category,
            String inputKind,
            boolean autoDetect,
            int autoOrder,
            boolean paged,
            String endpointPath,
            String endpointPurpose) {
        this(
                type,
                label,
                category,
                inputKind,
                autoDetect,
                autoOrder,
                paged,
                endpointPath,
                endpointPurpose,
                false,
                false,
                false);
    }

    public CameraAdapterDescriptor withCapabilities(boolean canDiscover, boolean canResolve) {
        return new CameraAdapterDescriptor(
                type,
                label,
                category,
                inputKind,
                autoDetect,
                autoOrder,
                paged,
                endpointPath,
                endpointPurpose,
                canDiscover,
                canResolve,
                canResolve);
    }

    public CameraAdapterDescriptor(
            String type,
            String label,
            String category,
            String inputKind,
            boolean autoDetect,
            int autoOrder,
            boolean paged) {
        this(
                type,
                label,
                category,
                inputKind,
                autoDetect,
                autoOrder,
                paged,
                "PLATFORM".equals(category) ? "/" : "",
                "PLATFORM".equals(category)
                        ? "PLATFORM_HTTP"
                        : "RTSP".equals(category) ? "RTSP" : "VENDOR_HTTP");
    }
}

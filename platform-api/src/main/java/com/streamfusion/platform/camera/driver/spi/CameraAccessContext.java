package com.streamfusion.platform.camera.driver.spi;

import java.net.URI;

/** Transient, already-authorized source snapshot; never persist or expose this object. */
public record CameraAccessContext(
        URI endpoint,
        String networkPolicyKey,
        String username,
        String password,
        int rtspPort,
        Runnable checkAuthorization,
        long deadlineNanos,
        int pageNumber,
        int pageSize,
        String regionIndexCode,
        boolean includeSubRegions) {
    public CameraAccessContext(
            URI endpoint,
            String networkPolicyKey,
            String username,
            String password,
            int rtspPort,
            Runnable checkAuthorization,
            long deadlineNanos,
            int pageNumber,
            int pageSize) {
        this(
                endpoint,
                networkPolicyKey,
                username,
                password,
                rtspPort,
                checkAuthorization,
                deadlineNanos,
                pageNumber,
                pageSize,
                null,
                false);
    }

    public CameraAccessContext(
            URI endpoint,
            String networkPolicyKey,
            String username,
            String password,
            int rtspPort,
            Runnable checkAuthorization,
            long deadlineNanos) {
        this(
                endpoint,
                networkPolicyKey,
                username,
                password,
                rtspPort,
                checkAuthorization,
                deadlineNanos,
                1,
                100);
    }

    public CameraAccessContext(
            URI endpoint,
            String networkPolicyKey,
            String username,
            String password,
            int rtspPort,
            Runnable checkAuthorization) {
        this(
                endpoint,
                networkPolicyKey,
                username,
                password,
                rtspPort,
                java.util.Objects.requireNonNull(checkAuthorization),
                System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60));
    }

    @Override
    public String toString() {
        return "CameraAccessContext[redacted]";
    }
}

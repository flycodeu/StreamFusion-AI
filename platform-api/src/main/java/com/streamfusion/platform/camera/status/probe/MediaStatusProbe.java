package com.streamfusion.platform.camera.status.probe;

import com.streamfusion.platform.camera.device.service.CameraStreamProfile;

/** Executes an owned media observation on behalf of the camera status worker. */
public interface MediaStatusProbe {
    CameraProbeResult execute(
            long checkId,
            String traceId,
            CameraStreamProfile profile,
            Runnable authorization,
            long deadlineNanos,
            RtspDescribeProbe.Cancellation cancellation);

    void requestRecovery();
}

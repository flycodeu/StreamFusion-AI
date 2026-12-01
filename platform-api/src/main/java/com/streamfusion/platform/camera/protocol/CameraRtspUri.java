package com.streamfusion.platform.camera.protocol;

import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import java.net.URI;

public final class CameraRtspUri {
    private CameraRtspUri() {}

    public static URI build(CameraAccessContext context, String path, String query) {
        try {
            if (context.rtspPort() < 1 || context.rtspPort() > 65535)
                throw new CameraAdapterException("INVALID_RTSP_PORT");
            return new URI(
                    "rtsp",
                    null,
                    context.endpoint().getHost(),
                    context.rtspPort(),
                    path,
                    query,
                    null);
        } catch (java.net.URISyntaxException ex) {
            throw new CameraAdapterException("INVALID_STREAM_URI");
        }
    }
}

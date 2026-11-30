package com.streamfusion.platform.camera.driver.dahua;

import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.access.adapter.CameraCatalogSupport;
import java.net.URI;
import java.util.regex.Pattern;

final class DahuaRtsp {
    private static final Pattern CHANNEL = Pattern.compile("Encode\\[([0-9]{1,5})\\]");

    private DahuaRtsp() {}

    static int channelIndex(String key, String error) {
        var match = CHANNEL.matcher(key);
        if (!match.matches()) throw new CameraAdapterException(error);
        int index = Integer.parseInt(match.group(1));
        if (index > 65534) throw new CameraAdapterException(error);
        return index;
    }

    static URI uri(CameraAccessContext context, int channelIndex, int subtype) {
        if (subtype < 0 || subtype > 255) throw new CameraAdapterException("LOCATOR_INVALID");
        return CameraCatalogSupport.rtsp(
                context,
                "/cam/realmonitor",
                "channel=" + (channelIndex + 1) + "&subtype=" + subtype);
    }
}

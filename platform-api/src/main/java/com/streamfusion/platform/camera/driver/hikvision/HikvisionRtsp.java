package com.streamfusion.platform.camera.driver.hikvision;

import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.access.adapter.CameraCatalogSupport;
import java.net.URI;
import java.util.regex.Pattern;

final class HikvisionRtsp {
    private static final Pattern PROFILE = Pattern.compile("[1-9][0-9]{0,8}");

    private HikvisionRtsp() {}

    static boolean supports(String token) {
        return token != null && PROFILE.matcher(token).matches();
    }

    static URI uri(CameraAccessContext context, String token) {
        if (!supports(token)) throw new CameraAdapterException("LOCATOR_INVALID");
        return CameraCatalogSupport.rtsp(context, "/Streaming/Channels/" + token, null);
    }
}

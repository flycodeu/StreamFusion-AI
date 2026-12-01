package com.streamfusion.platform.support;

import com.streamfusion.platform.camera.driver.dahua.DahuaProfileNameRule;
import com.streamfusion.platform.camera.driver.onvif.OnvifProfileNameRule;
import com.streamfusion.platform.camera.driver.profile.CameraStreamClassification;
import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.driver.registry.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.driver.rtsp.RtspStreamLocatorAdapter;
import com.streamfusion.platform.camera.driver.spi.CameraAccessAdapter;
import com.streamfusion.platform.camera.driver.url.UrlStreamLocatorAdapter;
import java.util.List;

public final class AccessDriverFixtures {
    private AccessDriverFixtures() {}

    public static CameraStreamClassification profileClassification() {
        return new CameraStreamClassification(
                List.of(new DahuaProfileNameRule(), new OnvifProfileNameRule()));
    }

    public static CameraAccessAdapterRegistry registry(List<CameraAccessAdapter> adapters) {
        return new CameraAccessAdapterRegistry(
                adapters,
                new StreamLocatorAdapterRegistry(
                        List.of(new RtspStreamLocatorAdapter(), new UrlStreamLocatorAdapter())));
    }
}

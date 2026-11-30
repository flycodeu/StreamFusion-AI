package com.streamfusion.platform.support;

import com.streamfusion.platform.camera.access.adapter.CameraAccessAdapter;
import com.streamfusion.platform.camera.access.adapter.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.locator.RtspStreamLocatorAdapter;
import com.streamfusion.platform.camera.locator.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.locator.UrlStreamLocatorAdapter;
import java.util.List;

public final class AccessDriverFixtures {
    private AccessDriverFixtures() {}

    public static CameraAccessAdapterRegistry registry(List<CameraAccessAdapter> adapters) {
        return new CameraAccessAdapterRegistry(
                adapters,
                new StreamLocatorAdapterRegistry(
                        List.of(new RtspStreamLocatorAdapter(), new UrlStreamLocatorAdapter())));
    }
}

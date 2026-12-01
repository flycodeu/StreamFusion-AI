package com.streamfusion.platform.camera.access.catalog;

import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import java.util.ArrayList;
import java.util.List;

/** Directory presentation for installed platform providers and available connection presets. */
public final class CameraPlatformOptions {
    private CameraPlatformOptions() {}

    public record PlatformPreset(
            String type, String label, String apiFamily, boolean available, String status) {}

    public static List<PlatformPreset> list(CameraAccessAdapterRegistry adapters) {
        var presets = new ArrayList<PlatformPreset>();
        for (var descriptor : adapters.descriptors()) {
            if ("PLATFORM".equals(descriptor.category()))
                presets.add(
                        new PlatformPreset(
                                descriptor.type(),
                                descriptor.label(),
                                adapters.platform(descriptor.type()).apiFamily(),
                                true,
                                "可读取目录；部署版本需核对"));
        }
        if (!adapters.supportsCategory("DAHUA_DSS", "PLATFORM"))
            presets.add(
                    new PlatformPreset(
                            "DAHUA_DSS", "大华 DSS", "版本待确定", false, "预设，尚未适配；需要对应版本的 API 与认证资料"));
        if (!adapters.supportsCategory("DAHUA_ICC", "PLATFORM"))
            presets.add(
                    new PlatformPreset(
                            "DAHUA_ICC",
                            "大华 ICC / iConnection Center",
                            "版本待确定",
                            false,
                            "预设，尚未适配；需要对应版本的 API 与认证资料"));
        return List.copyOf(presets);
    }
}

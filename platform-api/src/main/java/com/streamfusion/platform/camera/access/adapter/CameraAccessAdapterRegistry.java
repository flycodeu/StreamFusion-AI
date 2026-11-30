package com.streamfusion.platform.camera.access.adapter;

import com.streamfusion.platform.camera.locator.StreamLocatorAdapterRegistry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class CameraAccessAdapterRegistry {
    private final Map<String, CameraAccessAdapter> adapters;
    private final List<CameraAdapterDescriptor> descriptors;
    private final List<String> methods;

    public List<CameraAdapterDescriptor> descriptors() {
        return descriptors;
    }

    public record PlatformPreset(
            String type, String label, String apiFamily, boolean available, String status) {}

    public List<PlatformPreset> platformPresets() {
        var presets = new ArrayList<PlatformPreset>();
        for (var descriptor : descriptors) {
            if ("PLATFORM".equals(descriptor.category()))
                presets.add(
                        new PlatformPreset(
                                descriptor.type(),
                                descriptor.label(),
                                "HIK_PLATFORM".equals(descriptor.type())
                                        ? "Artemis 资源 API v2"
                                        : "注册驱动",
                                true,
                                "可读取目录；部署版本需核对"));
        }
        if (!adapters.containsKey("DAHUA_DSS"))
            presets.add(
                    new PlatformPreset(
                            "DAHUA_DSS", "大华 DSS", "版本待确定", false, "预设，尚未适配；需要对应版本的 API 与认证资料"));
        if (!adapters.containsKey("DAHUA_ICC"))
            presets.add(
                    new PlatformPreset(
                            "DAHUA_ICC",
                            "大华 ICC / iConnection Center",
                            "版本待确定",
                            false,
                            "预设，尚未适配；需要对应版本的 API 与认证资料"));
        return List.copyOf(presets);
    }

    public List<String> methods() {
        return methods;
    }

    public CameraAdapterDescriptor descriptor(String type) {
        return descriptors().stream()
                .filter(d -> d.type().equals(type))
                .findFirst()
                .orElseThrow(() -> new CameraAdapterException("PROTOCOL_NOT_SUPPORTED"));
    }

    public boolean supportsCategory(String type, String category) {
        return descriptors().stream()
                .anyMatch(d -> d.type().equals(type) && d.category().equals(category));
    }

    public boolean supportsSource(String type) {
        return descriptors.stream()
                .anyMatch(
                        d ->
                                d.type().equals(type)
                                        && switch (d.category()) {
                                            case "DEVICE", "PLATFORM", "RTSP", "STREAM" -> true;
                                            default -> false;
                                        });
    }

    public Map<String, Object> locatorConfiguration(
            String channelKey, CameraAccessCatalog.Locator locator) {
        return required(locator.kind()).locatorConfiguration(channelKey, locator);
    }

    public void validateCredentials(String type, String username, String password) {
        if (!"AUTO".equals(type)) required(type).validateCredentials(username, password);
    }

    public CameraPlatformAccessAdapter platform(String type) {
        if (!(required(type) instanceof CameraPlatformAccessAdapter platform))
            throw new CameraAdapterException("PROTOCOL_NOT_SUPPORTED");
        return platform;
    }

    public CameraAccessAdapterRegistry(
            List<CameraAccessAdapter> implementations, StreamLocatorAdapterRegistry locators) {
        var entries = new LinkedHashMap<String, CameraAccessAdapter>();
        var metadata = new ArrayList<CameraAdapterDescriptor>();
        for (var adapter : implementations) {
            var descriptor = adapter.descriptor();
            validateDescriptor(adapter, descriptor);
            if (entries.put(adapter.type(), adapter) != null)
                throw new IllegalStateException("Duplicate camera adapter");
            metadata.add(descriptor.withCapabilities(true, locators.supports(descriptor.type())));
        }
        adapters = Map.copyOf(entries);
        for (String type : locators.supportedKinds()) {
            if (entries.containsKey(type)) continue;
            var descriptor = locators.required(type).descriptor(type);
            validateLocatorDescriptor(type, descriptor);
            metadata.add(descriptor.withCapabilities(false, true));
        }
        descriptors =
                metadata.stream()
                        .sorted(
                                Comparator.comparingInt(CameraAdapterDescriptor::autoOrder)
                                        .thenComparing(CameraAdapterDescriptor::type))
                        .toList();
        var available = new ArrayList<String>();
        available.add("AUTO");
        descriptors.forEach(d -> available.add(d.type()));
        methods = List.copyOf(available);
    }

    private static void validateDescriptor(
            CameraAccessAdapter adapter, CameraAdapterDescriptor descriptor) {
        if (descriptor == null
                || descriptor.type() == null
                || !descriptor.type().equals(adapter.type())
                || !descriptor.type().matches("[A-Z][A-Z0-9_]{0,63}")
                || List.of("AUTO", "SCAN").contains(descriptor.type())
                || descriptor.label() == null
                || descriptor.label().isBlank())
            throw new IllegalStateException("Invalid camera adapter descriptor");

        boolean device = "DEVICE".equals(descriptor.category());
        boolean platform = "PLATFORM".equals(descriptor.category());
        String inputKind = device ? "DEVICE_LOGIN" : "PLATFORM_APPKEY";
        if (!device && !platform
                || !inputKind.equals(descriptor.inputKind())
                || descriptor.paged() && !platform
                || descriptor.autoDetect() && !device)
            throw new IllegalStateException("Invalid camera adapter descriptor");

        List<String> purposes =
                device ? List.of("DEVICE_HTTP", "VENDOR_HTTP", "ONVIF") : List.of("PLATFORM_HTTP");
        if (descriptor.endpointPath() == null
                || !descriptor.endpointPath().matches("(?:/[A-Za-z0-9_./-]*)?")
                || descriptor.endpointPurpose() == null
                || !purposes.contains(descriptor.endpointPurpose()))
            throw new IllegalStateException("Invalid camera adapter descriptor");
    }

    private static void validateLocatorDescriptor(String type, CameraAdapterDescriptor descriptor) {
        if (descriptor == null
                || !type.equals(descriptor.type())
                || descriptor.label() == null
                || descriptor.label().isBlank()
                || descriptor.autoDetect()
                || descriptor.paged())
            throw new IllegalStateException("Invalid resolve-only camera adapter descriptor");
        boolean valid =
                ("RTSP".equals(descriptor.category())
                                && "RTSP_URL".equals(descriptor.inputKind())
                                && "RTSP".equals(descriptor.endpointPurpose()))
                        || ("STREAM".equals(descriptor.category())
                                && "STREAM_URL".equals(descriptor.inputKind())
                                && "STREAM".equals(descriptor.endpointPurpose()));
        if (!valid) throw new IllegalStateException("Invalid resolve-only camera adapter input");
    }

    public CameraAccessCatalog discover(String type, CameraAccessContext context) {
        if (!"AUTO".equals(type)) return required(type).discover(context);
        CameraAccessCatalog partial = null;
        CameraAdapterException authenticationFailure = null;
        String fallbackWarning = null;
        for (String candidate :
                descriptors().stream()
                        .filter(CameraAdapterDescriptor::autoDetect)
                        .map(CameraAdapterDescriptor::type)
                        .toList()) {
            // A recognized vendor may use credentials independent of ONVIF. Try ONVIF once,
            // without retrying that vendor or sending credentials to other vendor protocols.
            if (fallbackWarning != null && !"ONVIF".equals(candidate)) continue;
            try {
                var catalog = required(candidate).discover(context);
                if (catalog.complete() || "ONVIF".equals(candidate)) {
                    if (partial != null && !catalog.complete()) return partial;
                    return fallbackWarning == null
                            ? catalog
                            : withWarning(catalog, fallbackWarning);
                }
                partial = catalog;
                fallbackWarning = "AUTO_NATIVE_CATALOG_PARTIAL";
            } catch (CameraAdapterException ex) {
                if ("AUTHENTICATION_FAILED".equals(ex.reasonCode())) {
                    authenticationFailure = ex;
                    fallbackWarning = "AUTO_NATIVE_AUTH_REJECTED";
                    continue;
                }
                if (!List.of("PROTOCOL_NOT_SUPPORTED", "ONVIF_MEDIA_NOT_SUPPORTED")
                        .contains(ex.reasonCode())) throw ex;
            }
        }
        if (partial != null) return partial;
        if (authenticationFailure != null) throw authenticationFailure;
        throw new CameraAdapterException("PROTOCOL_NOT_SUPPORTED");
    }

    private static CameraAccessCatalog withWarning(CameraAccessCatalog catalog, String warning) {
        var warnings = new ArrayList<>(catalog.warnings());
        warnings.add(warning);
        return new CameraAccessCatalog(
                catalog.adapterType(),
                catalog.device(),
                catalog.channels(),
                catalog.complete(),
                warnings,
                catalog.page(),
                catalog.observedAt());
    }

    private CameraAccessAdapter required(String type) {
        CameraAccessAdapter adapter = adapters.get(type);
        if (adapter == null) throw new CameraAdapterException("PROTOCOL_NOT_SUPPORTED");
        return adapter;
    }
}

package com.streamfusion.platform.camera.status.probe;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraDeviceEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.driver.rtsp.RtspStreamLocatorAdapter;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.locator.CameraLocatorConfiguration;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.locator.mapper.CameraLocatorMapper;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.entity.CameraCredentialEntity;
import com.streamfusion.platform.camera.source.entity.CameraEndpointEntity;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import com.streamfusion.platform.camera.source.mapper.CameraCredentialMapper;
import com.streamfusion.platform.camera.source.mapper.CameraEndpointMapper;
import com.streamfusion.platform.camera.source.mapper.CameraSourceMapper;
import com.streamfusion.platform.camera.status.CameraStatusLayer;
import com.streamfusion.platform.camera.status.execution.CameraStatusWorker;
import com.streamfusion.platform.common.exception.BusinessException;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Read-only configuration inspection. DNS and ONVIF resolution run only in the status worker. */
@Service
@RequiredArgsConstructor
public class CameraRtspTargetService {
    private final CameraLocatorMapper locators;
    private final CameraDeviceMapper devices;
    private final CameraSourceMapper sources;
    private final CameraEndpointMapper endpoints;
    private final CameraCredentialMapper credentials;
    private final CameraCryptoService crypto;
    private final CameraNetworkPolicy rules;
    private final CameraProperties properties;
    private final CameraStatusStreamResolver streams;

    public CameraStatusLayer effectiveLayer(long profileId, CameraStatusLayer requested) {
        var locator = locators.selectById(profileId);
        if (locator != null && CameraStreamProtocol.stream(locator.getLocatorKind())) {
            return CameraStatusLayer.MEDIA;
        }
        if (locator != null && streams.reportsUpstream(locator.getLocatorKind())) {
            return CameraStatusLayer.UPSTREAM;
        }
        return requested == CameraStatusLayer.UPSTREAM ? CameraStatusLayer.CONTROL : requested;
    }

    public List<String> upstreamKinds() {
        return streams.upstreamKinds();
    }

    public Set<Long> platformProfiles(List<Long> profileIds) {
        if (profileIds.isEmpty()) return Set.of();
        return locators.selectByIds(profileIds).stream()
                .filter(l -> streams.reportsUpstream(l.getLocatorKind()))
                .map(CameraLocatorEntity::getProfileId)
                .collect(Collectors.toSet());
    }

    public Set<Long> streamProfiles(List<Long> profileIds) {
        if (profileIds.isEmpty()) return Set.of();
        return locators.selectByIds(profileIds).stream()
                .filter(l -> CameraStreamProtocol.stream(l.getLocatorKind()))
                .map(CameraLocatorEntity::getProfileId)
                .collect(Collectors.toSet());
    }

    public record Inspection(
            RtspDescribeProbe.Target target,
            byte[] connectionDigest,
            String blockingReasonCode,
            CameraStatusWorker.TargetResolver targetResolver) {
        public Inspection(
                RtspDescribeProbe.Target target,
                byte[] connectionDigest,
                String blockingReasonCode) {
            this(target, connectionDigest, blockingReasonCode, null);
        }

        @Override
        public String toString() {
            return "Inspection[redacted]";
        }
    }

    public record PageInspections(Map<Long, Inspection> current, Map<Long, Inspection> observed) {}

    public Inspection inspect(
            CameraChannelEntity camera,
            CameraProfileEntity profile,
            String keyId,
            Runnable authorizationCheck) {
        if (!matchesChannel(camera, profile)) return blocked("TARGET_DELETED");
        var source = sources.selectById(profile.getSourceId());
        boolean deviceEnabled = enabledDevice(devices.selectById(camera.getDeviceId()));
        var locator = locators.selectById(profile.getId());
        var endpoint =
                locator == null
                        ? null
                        : findEndpoint(profile.getSourceId(), locator.getEndpointPurpose());
        Supplier<CameraCredentialEntity> lazyCredential =
                () ->
                        endpoint == null || endpoint.getCredentialId() == null
                                ? null
                                : credentials.selectById(endpoint.getCredentialId());
        return evaluate(
                new TargetMaterials(
                        camera, deviceEnabled, profile, source, locator, endpoint, lazyCredential),
                keyId,
                authorizationCheck);
    }

    public PreparedBatch prepareBatch(
            List<? extends CameraChannelEntity> cameras, List<CameraProfileEntity> profiles) {
        if (profiles == null || profiles.isEmpty()) return PreparedBatch.EMPTY;
        var cameraById = new HashMap<Long, CameraChannelEntity>();
        if (cameras != null) {
            for (var c : cameras) if (c != null) cameraById.put(c.getId(), c);
        }
        var deviceIds =
                cameraById.values().stream()
                        .map(CameraChannelEntity::getDeviceId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
        Set<Long> enabledDevices =
                deviceIds.isEmpty()
                        ? Set.of()
                        : devices.selectByIds(deviceIds).stream()
                                .filter(CameraRtspTargetService::enabledDevice)
                                .map(CameraDeviceEntity::getId)
                                .collect(Collectors.toSet());
        var profileIds = profiles.stream().map(CameraProfileEntity::getId).distinct().toList();
        var sourceIds = profiles.stream().map(CameraProfileEntity::getSourceId).distinct().toList();

        var sourceById = new HashMap<Long, CameraSourceEntity>();
        for (var s : sources.selectBatchIds(sourceIds)) sourceById.put(s.getId(), s);

        var locatorByProfile = new HashMap<Long, CameraLocatorEntity>();
        var platformIds = new HashSet<Long>();
        var streamIds = new HashSet<Long>();
        for (var l : locators.selectBatchIds(profileIds)) {
            locatorByProfile.put(l.getProfileId(), l);
            if (streams.reportsUpstream(l.getLocatorKind())) platformIds.add(l.getProfileId());
            if (CameraStreamProtocol.stream(l.getLocatorKind())) streamIds.add(l.getProfileId());
        }

        var endpointBySource = new HashMap<String, CameraEndpointEntity>();
        for (var e : endpoints.selectBySources(sourceIds)) {
            endpointBySource.put(e.getSourceId() + "/" + e.getPurpose(), e);
        }

        var credentialIds =
                endpointBySource.values().stream()
                        .map(CameraEndpointEntity::getCredentialId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
        var credentialById = new HashMap<Long, CameraCredentialEntity>();
        if (!credentialIds.isEmpty()) {
            for (var c : credentials.selectBatchIds(credentialIds))
                credentialById.put(c.getId(), c);
        }

        return new PreparedBatch(
                this,
                cameraById,
                enabledDevices,
                sourceById,
                locatorByProfile,
                endpointBySource,
                credentialById,
                Set.copyOf(platformIds),
                Set.copyOf(streamIds));
    }

    /** A request-local read: four SQL batches, shared by current-key and observation-key checks. */
    public PageInspections inspectBatch(
            List<? extends CameraChannelEntity> cameras,
            List<CameraProfileEntity> profiles,
            String activeKeyId,
            Map<Long, String> observationKeys) {
        return prepareBatch(cameras, profiles).inspect(profiles, activeKeyId, observationKeys);
    }

    public static void requireRunnable(Inspection inspection) {
        if (inspection.blockingReasonCode() != null) {
            throw new CameraAdapterException(
                    "CONFIGURATION_UNAVAILABLE".equals(inspection.blockingReasonCode())
                            ? "CONFIGURATION_UNAVAILABLE"
                            : "CONFIGURATION_CHANGED");
        }
    }

    /** Preloaded per-request snapshot that avoids repeating SQL batches or AES-GCM decryptions. */
    public static final class PreparedBatch {
        private static final PreparedBatch EMPTY =
                new PreparedBatch(
                        null, Map.of(), Set.of(), Map.of(), Map.of(), Map.of(), Map.of(), Set.of(),
                        Set.of());

        private final CameraRtspTargetService owner;
        private final Map<Long, CameraChannelEntity> cameraById;
        private final Set<Long> enabledDevices;
        private final Map<Long, CameraSourceEntity> sourceById;
        private final Map<Long, CameraLocatorEntity> locatorByProfile;
        private final Map<String, CameraEndpointEntity> endpointBySource;
        private final Map<Long, CameraCredentialEntity> credentialById;
        private final Set<Long> platformProfileIds;
        private final Set<Long> streamProfileIds;
        private final Map<InspectionKey, Inspection> memo = new HashMap<>();

        private PreparedBatch(
                CameraRtspTargetService owner,
                Map<Long, CameraChannelEntity> cameraById,
                Set<Long> enabledDevices,
                Map<Long, CameraSourceEntity> sourceById,
                Map<Long, CameraLocatorEntity> locatorByProfile,
                Map<String, CameraEndpointEntity> endpointBySource,
                Map<Long, CameraCredentialEntity> credentialById,
                Set<Long> platformProfileIds,
                Set<Long> streamProfileIds) {
            this.owner = owner;
            this.cameraById = cameraById;
            this.enabledDevices = enabledDevices;
            this.sourceById = sourceById;
            this.locatorByProfile = locatorByProfile;
            this.endpointBySource = endpointBySource;
            this.credentialById = credentialById;
            this.platformProfileIds = platformProfileIds;
            this.streamProfileIds = streamProfileIds;
        }

        public Set<Long> platformProfiles() {
            return platformProfileIds;
        }

        public Set<Long> streamProfiles() {
            return streamProfileIds;
        }

        public PageInspections inspect(
                List<CameraProfileEntity> applicableProfiles,
                String activeKeyId,
                Map<Long, String> observationKeys) {
            if (owner == null || applicableProfiles == null || applicableProfiles.isEmpty()) {
                return new PageInspections(Map.of(), Map.of());
            }
            var current = new HashMap<Long, Inspection>();
            var observed = new HashMap<Long, Inspection>();
            for (var profile : applicableProfiles) {
                Inspection cur =
                        activeKeyId == null
                                ? blocked("CONFIGURATION_UNAVAILABLE")
                                : evaluateMemoized(profile, activeKeyId);
                current.put(profile.getId(), cur);
                String obsKey =
                        observationKeys == null ? null : observationKeys.get(profile.getId());
                if (obsKey != null) {
                    observed.put(
                            profile.getId(),
                            Objects.equals(activeKeyId, obsKey)
                                    ? cur
                                    : evaluateMemoized(profile, obsKey));
                }
            }
            return new PageInspections(current, observed);
        }

        private Inspection evaluateMemoized(CameraProfileEntity profile, String keyId) {
            return memo.computeIfAbsent(
                    new InspectionKey(profile.getId(), keyId),
                    ignored -> {
                        var locator = locatorByProfile.get(profile.getId());
                        var endpoint =
                                locator == null
                                        ? null
                                        : endpointBySource.get(
                                                profile.getSourceId()
                                                        + "/"
                                                        + locator.getEndpointPurpose());
                        var credential =
                                endpoint == null || endpoint.getCredentialId() == null
                                        ? null
                                        : credentialById.get(endpoint.getCredentialId());
                        var camera = cameraById.get(profile.getChannelId());
                        var materials =
                                new TargetMaterials(
                                        camera,
                                        camera != null
                                                && camera.getDeviceId() != null
                                                && enabledDevices.contains(camera.getDeviceId()),
                                        profile,
                                        sourceById.get(profile.getSourceId()),
                                        locator,
                                        endpoint,
                                        () -> credential);
                        return owner.evaluate(materials, keyId, () -> {});
                    });
        }
    }

    private Inspection evaluate(TargetMaterials m, String keyId, Runnable authorizationCheck) {
        String structuralBlock = validateStructure(m);
        if (structuralBlock != null) return blocked(structuralBlock);

        boolean direct = "RTSP".equals(m.locator().getLocatorKind());
        boolean platform = streams.reportsUpstream(m.locator().getLocatorKind());
        boolean stream = CameraStreamProtocol.stream(m.locator().getLocatorKind());

        try {
            JsonNode config = CameraLocatorConfiguration.read(crypto, m.locator());
            ResolvedAuth auth = resolveCredentials(m.source(), m.endpoint(), m.credential());
            if (auth.blockedReason() != null) return blocked(auth.blockedReason());

            HostPort targetHostPort = resolveHostPort(m.source(), config, m.endpoint(), direct);

            String host;
            try {
                host = rules.host(targetHostPort.host(), m.source().getNetworkPolicyKey());
                CameraNetworkPolicy.port(targetHostPort.port());
            } catch (BusinessException ex) {
                return blocked("NETWORK_BLOCKED");
            }

            var context =
                    buildAccessContext(
                            m.source(),
                            m.endpoint(),
                            direct ? m.endpoint().getHost() : host,
                            targetHostPort.port(),
                            auth,
                            authorizationCheck);
            if (platform) streams.validateConfiguration(m.locator(), config, context);
            URI uri = platform ? null : streams.configuredUri(m.locator(), config, context);
            if (!platform && !stream) CameraStatusStreamResolver.validateRtsp(uri);

            byte[] digest =
                    buildConnectionDigest(
                            keyId, m, config, context, auth, host, targetHostPort.port());
            String lifecycleBlock = computeLifecycleBlock(m);
            var target =
                    platform || stream
                            ? null
                            : new RtspDescribeProbe.Target(
                                    uri,
                                    m.source().getNetworkPolicyKey(),
                                    auth.username(),
                                    auth.password(),
                                    authorizationCheck);
            var resolver =
                    direct || platform ? null : streams.deferred(m.locator(), config, context);
            return new Inspection(target, digest, lifecycleBlock, resolver);
        } catch (CameraAdapterException ex) {
            return blocked(ex.reasonCode());
        } catch (BusinessException ex) {
            return blocked("CONFIGURATION_UNAVAILABLE");
        } catch (IllegalArgumentException ex) {
            return blocked("LOCATOR_INVALID");
        }
    }

    private String validateStructure(TargetMaterials m) {
        if (!matchesChannel(m.camera(), m.profile())) return "TARGET_DELETED";
        if (m.source() == null) return "CONFIGURATION_UNAVAILABLE";
        if (m.locator() == null) {
            return ("RTSP".equals(m.source().getAdapterType())
                            || streams.supports(m.source().getAdapterType()))
                    ? "LOCATOR_NOT_CONFIGURED"
                    : "SOURCE_PROTOCOL_NOT_SUPPORTED";
        }
        if (!m.profile().getSourceId().equals(m.locator().getSourceId())) return "LOCATOR_INVALID";
        String kind = m.locator().getLocatorKind();
        boolean direct = "RTSP".equals(kind);
        if (!streams.supports(kind) || !kind.equals(m.source().getAdapterType())) {
            return "SOURCE_PROTOCOL_NOT_SUPPORTED";
        }
        if (!streams.acceptsEndpoint(kind, m.locator().getEndpointPurpose()))
            return "LOCATOR_INVALID";
        if (m.endpoint() == null) {
            return direct ? "RTSP_ENDPOINT_NOT_CONFIGURED" : "LOCATOR_NOT_CONFIGURED";
        }
        if (!m.source().getId().equals(m.endpoint().getSourceId())
                || !Objects.equals(m.locator().getEndpointPurpose(), m.endpoint().getPurpose())
                || !acceptsScheme(kind, direct, m.endpoint().getScheme())) {
            return "LOCATOR_INVALID";
        }
        return null;
    }

    private static boolean acceptsScheme(String kind, boolean direct, String scheme) {
        if (CameraStreamProtocol.stream(kind)) {
            return CameraStreamProtocol.valueOf(kind).accepts(scheme);
        }
        return direct ? "rtsp".equals(scheme) : "http".equals(scheme) || "https".equals(scheme);
    }

    private ResolvedAuth resolveCredentials(
            CameraSourceEntity source,
            CameraEndpointEntity endpoint,
            Supplier<CameraCredentialEntity> credentialLoader) {
        if ("NONE".equals(endpoint.getAuthMode())) {
            return endpoint.getCredentialId() == null
                    ? new ResolvedAuth(null, null, null, null)
                    : ResolvedAuth.blocked("LOCATOR_INVALID");
        }
        if (!"DRIVER_NEGOTIATED".equals(endpoint.getAuthMode())
                || endpoint.getCredentialId() == null) {
            return ResolvedAuth.blocked("LOCATOR_INVALID");
        }
        var cred = credentialLoader.get();
        if (cred == null
                || !source.getId().equals(cred.getSourceId())
                || !Objects.equals(endpoint.getPurpose(), cred.getPurpose())) {
            return ResolvedAuth.blocked("LOCATOR_INVALID");
        }
        var secret =
                crypto.decrypt(
                        CameraCryptoService.credentialAad(cred),
                        new CameraCryptoService.Envelope(
                                cred.getEncryptionKeyId(),
                                cred.getSecretNonce(),
                                cred.getSecretCiphertext(),
                                cred.getSecretTag()));
        return new ResolvedAuth(
                secret.path("username").asText(),
                secret.path("password").asText(),
                cred.getPurpose(),
                null);
    }

    private static HostPort resolveHostPort(
            CameraSourceEntity source,
            JsonNode config,
            CameraEndpointEntity endpoint,
            boolean direct) {
        if (!direct) {
            int port = source.getRtspPort() == null ? 554 : source.getRtspPort();
            return new HostPort(endpoint.getHost(), port);
        }
        var rtsp = RtspStreamLocatorAdapter.configuration(config);
        if ("SOURCE".equals(rtsp.hostMode()))
            return new HostPort(endpoint.getHost(), endpoint.getPort());
        return new HostPort(rtsp.host(), rtsp.port());
    }

    private static CameraAccessContext buildAccessContext(
            CameraSourceEntity source,
            CameraEndpointEntity endpoint,
            String host,
            int rtspPort,
            ResolvedAuth auth,
            Runnable authorizationCheck) {
        CameraNetworkPolicy.port(endpoint.getPort());
        String bracketed = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        String basePath =
                endpoint.getBasePath() == null || endpoint.getBasePath().isEmpty()
                        ? "/"
                        : endpoint.getBasePath();
        URI controlUri =
                URI.create(
                        endpoint.getScheme()
                                + "://"
                                + bracketed
                                + ":"
                                + endpoint.getPort()
                                + basePath);
        return new CameraAccessContext(
                controlUri,
                source.getNetworkPolicyKey(),
                auth.username(),
                auth.password(),
                rtspPort,
                authorizationCheck,
                0);
    }

    private byte[] buildConnectionDigest(
            String keyId,
            TargetMaterials m,
            JsonNode config,
            CameraAccessContext context,
            ResolvedAuth auth,
            String host,
            int port) {
        var semantic = new LinkedHashMap<String, Object>();
        semantic.put("cameraId", m.camera().getId().toString());
        semantic.put("profileId", m.profile().getId().toString());
        semantic.put("sourceId", m.source().getId().toString());
        semantic.put("sourceEnabled", m.source().getEnabled());
        semantic.put("cameraLifecycle", m.camera().getLifecycle());
        semantic.put("profileEnabled", m.profile().getEnabled());
        semantic.put("sourceAdapter", m.source().getAdapterType());
        semantic.put("host", host);
        semantic.put("port", port);
        semantic.put("endpointPurpose", m.endpoint().getPurpose());
        semantic.put("authMode", m.endpoint().getAuthMode());
        semantic.put("credentialPurpose", auth.purpose());
        semantic.put("username", auth.username());
        semantic.put("password", auth.password());
        semantic.put("networkPolicyKey", m.source().getNetworkPolicyKey());
        semantic.put(
                "networkPolicy",
                properties.getNetworkPolicies().get(m.source().getNetworkPolicyKey()));
        semantic.put("locatorKind", m.locator().getLocatorKind());
        semantic.put("protocolConfig", config);
        semantic.put("controlEndpoint", context.endpoint().toASCIIString());
        return crypto.digest(keyId, "camera-status-connection", semantic);
    }

    private static String computeLifecycleBlock(TargetMaterials target) {
        if (!Boolean.TRUE.equals(target.source().getEnabled())) return "SOURCE_DISABLED";
        if (!"ENABLED".equals(target.camera().getLifecycle())) return "CHANNEL_DISABLED";
        if (!target.deviceEnabled()) return "DEVICE_DISABLED";
        if (!Boolean.TRUE.equals(target.profile().getEnabled())) return "PROFILE_DISABLED";
        return null;
    }

    private static boolean enabledDevice(CameraDeviceEntity device) {
        return device != null && "ENABLED".equals(device.getLifecycle());
    }

    private static boolean matchesChannel(CameraChannelEntity camera, CameraProfileEntity profile) {
        return camera != null && profile != null && camera.getId().equals(profile.getChannelId());
    }

    private CameraEndpointEntity findEndpoint(long sourceId, String purpose) {
        return endpoints.selectOne(
                new LambdaQueryWrapper<CameraEndpointEntity>()
                        .eq(CameraEndpointEntity::getSourceId, sourceId)
                        .eq(CameraEndpointEntity::getPurpose, purpose));
    }

    private static Inspection blocked(String reason) {
        return new Inspection(null, null, reason);
    }

    private record InspectionKey(long profileId, String keyId) {}

    private record TargetMaterials(
            CameraChannelEntity camera,
            boolean deviceEnabled,
            CameraProfileEntity profile,
            CameraSourceEntity source,
            CameraLocatorEntity locator,
            CameraEndpointEntity endpoint,
            Supplier<CameraCredentialEntity> credential) {}

    private record ResolvedAuth(
            String username, String password, String purpose, String blockedReason) {
        static ResolvedAuth blocked(String reason) {
            return new ResolvedAuth(null, null, null, reason);
        }
    }

    private record HostPort(String host, Integer port) {}
}

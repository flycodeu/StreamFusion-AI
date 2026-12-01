package com.streamfusion.platform.camera.locator;

import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.driver.registry.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.driver.rtsp.RtspStreamLocatorAdapter;
import com.streamfusion.platform.camera.driver.spi.CameraAccessCatalog;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.locator.dto.CameraLocatorDto;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.locator.mapper.CameraLocatorMapper;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.CameraSourceQueries;
import com.streamfusion.platform.camera.source.CameraSourceRules;
import com.streamfusion.platform.camera.source.CameraSourceService;
import com.streamfusion.platform.camera.source.dto.SecretWrite;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persistent RTSP locators. Public summaries never include even an encoded path or query. */
@Service
@RequiredArgsConstructor
public class CameraLocatorService {
    private final CameraLocatorMapper locators;
    private final com.streamfusion.platform.camera.source.mapper.CameraSourceMapper sourceRows;
    private final CameraSourceService sources;
    private final CameraSourceQueries sourceQueries;
    private final CameraNetworkPolicy rules;
    private final CameraCryptoService crypto;
    private final Clock clock;
    private final CameraAccessAdapterRegistry adapters;
    private final StreamLocatorAdapterRegistry drivers;

    @Transactional(propagation = Propagation.MANDATORY)
    public void create(long sourceId, long profileId, String externalKey, CameraLocatorDto input) {
        save(sourceId, profileId, externalKey, input, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void update(long sourceId, long profileId, String externalKey, CameraLocatorDto input) {
        var current = locators.selectById(profileId);
        if (current == null || current.getSourceId() != sourceId)
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        if (CameraStreamProtocol.stream(current.getLocatorKind())) {
            updateStream(sourceId, input, current);
            return;
        }
        if (!"RTSP".equals(current.getLocatorKind()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        save(sourceId, profileId, externalKey, input, current);
    }

    public boolean valid(long profileId) {
        var locator = locators.selectById(profileId);
        if (locator == null) return false;
        if (!CameraLocatorConfiguration.stored(locator)
                || !drivers.supports(locator.getLocatorKind())) return false;
        var source = sourceRows.selectById(locator.getSourceId());
        return source != null && Boolean.TRUE.equals(source.getEnabled());
    }

    public Map<String, Object> summary(long profileId, boolean admin) {
        return formatSummary(locators.selectById(profileId), admin);
    }

    public Map<Long, Map<String, Object>> summaries(
            java.util.Collection<Long> profileIds, boolean admin) {
        if (profileIds == null || profileIds.isEmpty()) return Map.of();
        var ids = profileIds.stream().distinct().toList();
        var byProfile = new java.util.HashMap<Long, CameraLocatorEntity>();
        for (var row : locators.selectBatchIds(ids)) {
            byProfile.put(row.getProfileId(), row);
        }
        var result = new LinkedHashMap<Long, Map<String, Object>>(ids.size());
        for (Long id : ids) {
            result.put(id, formatSummary(byProfile.get(id), admin));
        }
        return result;
    }

    private Map<String, Object> formatSummary(CameraLocatorEntity locator, boolean admin) {
        if (!CameraLocatorConfiguration.stored(locator)
                || !drivers.supports(locator.getLocatorKind())) return Map.of("configured", false);
        var summary = new LinkedHashMap<String, Object>();
        summary.put("locatorKind", locator.getLocatorKind());
        summary.put("configured", true);
        summary.put("editable", CameraStreamProtocol.supports(locator.getLocatorKind()));
        if (!"RTSP".equals(locator.getLocatorKind())) return summary;
        try {
            var c =
                    RtspStreamLocatorAdapter.configuration(
                            CameraLocatorConfiguration.read(crypto, locator));
            summary.put("hostMode", c.hostMode());
            summary.put("transport", c.transport());
            summary.put("host", c.host());
            summary.put("port", c.port());
            if (admin) {
                summary.put("pathConfigured", true);
                summary.put("queryConfigured", !c.rawQuery().isEmpty());
            }
        } catch (CameraAdapterException ex) {
            summary.put("configured", false);
        }
        return summary;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void delete(long profileId) {
        locators.deleteById(profileId);
    }

    /** Protocol identity is encrypted; a resolved temporary URI is deliberately never persisted. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void createImported(
            long sourceId,
            long profileId,
            String channelKey,
            String profileKey,
            CameraAccessCatalog.Locator locator,
            int rtspPort) {
        if (locator == null || !adapters.supportsSource(locator.kind()))
            throw CameraSourceRules.invalid();
        String identity =
                crypto.canonical(Map.of("channelKey", channelKey, "profileKey", profileKey));
        if ("RTSP".equals(locator.kind())) {
            var uri = locator.uri();
            if (uri == null
                    || !"rtsp".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getRawFragment() != null
                    || uri.getRawUserInfo() != null) throw CameraSourceRules.invalid();
            create(
                    sourceId,
                    profileId,
                    identity,
                    new CameraLocatorDto(
                            "EXPLICIT",
                            uri.getHost().replace("[", "").replace("]", ""),
                            uri.getPort() < 0 ? 554 : uri.getPort(),
                            new SecretWrite(
                                    "REPLACE",
                                    uri.getRawPath() == null || uri.getRawPath().isEmpty()
                                            ? "/"
                                            : uri.getRawPath()),
                            new SecretWrite(
                                    "REPLACE", uri.getRawQuery() == null ? "" : uri.getRawQuery()),
                            "TCP"));
            return;
        }
        var source = sourceQueries.requireSource(sourceId);
        if (!locator.kind().equals(source.getAdapterType())
                || !Boolean.TRUE.equals(source.getEnabled()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        CameraNetworkPolicy.port(rtspPort);
        Map<String, Object> config = new LinkedHashMap<>();
        if (CameraStreamProtocol.stream(locator.kind())) {
            var uri =
                    CameraStreamProtocol.valueOf(locator.kind())
                            .parse(locator.uri().toASCIIString());
            if (uri.getRawUserInfo() != null) throw CameraSourceRules.invalid();
            config.put("uri", uri.toASCIIString());
        } else config.putAll(adapters.locatorConfiguration(channelKey, locator));
        var row = new CameraLocatorEntity();
        row.setProfileId(profileId);
        row.setSourceId(sourceId);
        row.setLocatorKind(locator.kind());
        row.setEndpointPurpose(sources.endpointPurpose(sourceId));
        row.setIdentityDigest(identityDigest(sourceId, identity));
        var endpoint = sourceQueries.endpoint(sourceId);
        try {
            var driver = drivers.required(row.getLocatorKind());
            if (!driver.acceptsEndpoint(endpoint.getPurpose())) throw CameraSourceRules.invalid();
            driver.validateConfiguration(
                    crypto.toNode(config),
                    new CameraAccessContext(
                            new java.net.URI(
                                    endpoint.getScheme(),
                                    null,
                                    endpoint.getHost(),
                                    endpoint.getPort(),
                                    endpoint.getBasePath(),
                                    null,
                                    null),
                            source.getNetworkPolicyKey(),
                            null,
                            null,
                            rtspPort,
                            () -> {}));
        } catch (CameraAdapterException | java.net.URISyntaxException ex) {
            throw CameraSourceRules.invalid();
        }
        CameraLocatorConfiguration.write(crypto, row, config);
        row.setCreatedAt(now());
        row.setUpdatedAt(row.getCreatedAt());
        locators.insert(row);
    }

    private byte[] identityDigest(long sourceId, String externalKey) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(
                            crypto.canonical(
                                            Map.of(
                                                    "sourceId",
                                                    Long.toString(sourceId),
                                                    "externalKey",
                                                    externalKey))
                                    .getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    /** URL remains write-only. A source groups URLs on one immutable origin. */
    private void updateStream(long sourceId, CameraLocatorDto input, CameraLocatorEntity current) {
        if (input == null
                || input.fullUrl() == null
                || !"TCP".equals(input.transport())
                || input.hostMode() != null
                || input.host() != null
                || input.port() != null
                || input.pathSecret() != null
                || input.querySecret() != null) throw CameraSourceRules.invalid();
        var source = sourceQueries.requireSource(sourceId);
        var protocol = CameraStreamProtocol.valueOf(current.getLocatorKind());
        var uri = protocol.parse(input.fullUrl());
        if (!current.getLocatorKind().equals(source.getAdapterType())
                || uri.getRawUserInfo() != null) throw CameraSourceRules.invalid();
        var old = readForUpdate(current);
        var previous = protocol.parse(old.path("uri").asText());
        if (!uri.getHost().equalsIgnoreCase(previous.getHost())
                || protocol.port(uri) != protocol.port(previous)
                || !uri.getScheme().equalsIgnoreCase(previous.getScheme()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        var config = new LinkedHashMap<String, Object>();
        old.fields().forEachRemaining(e -> config.put(e.getKey(), e.getValue()));
        config.put("uri", uri.toASCIIString());
        CameraLocatorConfiguration.write(crypto, current, config);
        current.setUpdatedAt(now());
        locators.updateById(current);
    }

    private void save(
            long sourceId,
            long profileId,
            String externalKey,
            CameraLocatorDto input,
            CameraLocatorEntity current) {
        if (input == null || !"TCP".equals(input.transport())) throw CameraSourceRules.invalid();
        if (input.fullUrl() != null) {
            if (input.hostMode() != null
                    || input.host() != null
                    || input.port() != null
                    || input.pathSecret() != null
                    || input.querySecret() != null) throw CameraSourceRules.invalid();
            var uri = CameraStreamProtocol.RTSP.parse(input.fullUrl());
            if (uri.getRawUserInfo() != null) throw CameraSourceRules.invalid();
            input =
                    new CameraLocatorDto(
                            "EXPLICIT",
                            uri.getHost().replace("[", "").replace("]", ""),
                            uri.getPort() < 0 ? 554 : uri.getPort(),
                            new SecretWrite("REPLACE", uri.getRawPath()),
                            new SecretWrite(
                                    "REPLACE", uri.getRawQuery() == null ? "" : uri.getRawQuery()),
                            "TCP");
        }
        var source = sources.requireManualSource(sourceId, null);
        if (!"RTSP".equals(source.getAdapterType())) throw CameraSourceRules.invalid();
        String host = null;
        Integer port = null;
        if ("SOURCE".equals(input.hostMode())) {
            if (input.host() != null || input.port() != null) throw CameraSourceRules.invalid();
        } else if ("EXPLICIT".equals(input.hostMode())) {
            host = rules.host(input.host(), source.getNetworkPolicyKey());
            CameraNetworkPolicy.port(input.port());
            port = input.port();
        } else throw CameraSourceRules.invalid();
        String oldPath = null, oldQuery = null;
        if (current != null) {
            var plain = readForUpdate(current);
            oldPath = plain.path("encodedPath").asText();
            oldQuery = plain.path("rawQuery").asText();
        }
        String path = CameraSourceRules.secret(input.pathSecret(), oldPath, 2048, false);
        String query = CameraSourceRules.secret(input.querySecret(), oldQuery, 4096, true);
        var config = new LinkedHashMap<String, Object>();
        config.put("hostMode", input.hostMode());
        config.put("transport", input.transport());
        config.put("encodedPath", path);
        config.put("rawQuery", query);
        if (host != null) {
            config.put("host", host);
            config.put("port", port);
        }
        try {
            drivers.required("RTSP")
                    .resolve(
                            null,
                            crypto.toNode(config),
                            new CameraAccessContext(
                                    java.net.URI.create("rtsp://validation.invalid:554"),
                                    source.getNetworkPolicyKey(),
                                    null,
                                    null,
                                    554,
                                    () -> {}));
        } catch (CameraAdapterException ex) {
            throw CameraSourceRules.invalid();
        }
        boolean fresh = current == null;
        if (fresh) {
            current = new CameraLocatorEntity();
            current.setProfileId(profileId);
            current.setSourceId(sourceId);
            current.setLocatorKind("RTSP");
            current.setEndpointPurpose("RTSP");
            current.setCreatedAt(now());
            current.setIdentityDigest(identityDigest(sourceId, externalKey));
        }
        CameraLocatorConfiguration.write(crypto, current, config);
        current.setUpdatedAt(now());
        if (fresh) locators.insert(current);
        else locators.updateById(current);
    }

    private com.fasterxml.jackson.databind.JsonNode readForUpdate(CameraLocatorEntity current) {
        try {
            return CameraLocatorConfiguration.read(crypto, current);
        } catch (CameraAdapterException ex) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
    }

    private LocalDateTime now() {
        return PlatformTime.now(clock);
    }
}

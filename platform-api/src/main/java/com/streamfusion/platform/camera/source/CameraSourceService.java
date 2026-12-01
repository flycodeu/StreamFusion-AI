package com.streamfusion.platform.camera.source;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.camera.access.model.CameraConnection;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.device.CameraCreateService;
import com.streamfusion.platform.camera.device.dto.CameraManualConnectionDto;
import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.driver.rtsp.RtspStreamLocatorAdapter;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.locator.CameraLocatorConfiguration;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.locator.mapper.CameraLocatorMapper;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.camera.source.dto.CameraSourceUpdateDto;
import com.streamfusion.platform.camera.source.dto.CameraSourceWriteDto;
import com.streamfusion.platform.camera.source.dto.SecretWrite;
import com.streamfusion.platform.camera.source.entity.CameraCredentialEntity;
import com.streamfusion.platform.camera.source.entity.CameraEndpointEntity;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import com.streamfusion.platform.camera.source.mapper.CameraSourceMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.common.validation.VersionCounter;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CameraSourceService {
    private final CameraSourceMapper sources;
    private final CameraLocatorMapper locators;
    private final CameraCryptoService crypto;
    private final CameraAccessService access;
    private final CameraNetworkPolicy rules;
    private final CameraSourceQueries queries;
    private final CameraProperties properties;
    private final CameraAccessAdapterRegistry adapters;
    private final CameraCreateService creates;
    private final CameraSourceEndpointStore endpointStore;
    private final AuditService audit;
    private final Clock clock;

    private record CredentialChange(CameraCredentialEntity credential, boolean remove) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> create(CameraSourceWriteDto input, AuditContextDto context) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        if (input == null) throw CameraSourceRules.invalid();
        return creates.execute(
                "CREATE_SOURCE",
                null,
                input.clientRequestId(),
                input,
                () -> insertSource(input, actor, context, 554),
                result -> queries.requireSource(Long.parseLong(result.get("sourceId").toString())));
    }

    private Map<String, Object> insertSource(
            CameraSourceWriteDto input,
            CameraAccessService.Actor actor,
            AuditContextDto context,
            Integer mediaPort) {
        String category = category(input.connectionCategory(), input.adapterType());
        if (input.endpoints() == null
                || input.endpoints().size() != 1
                || input.credentials() != null && input.credentials().size() > 1)
            throw CameraSourceRules.invalid();
        var source = new CameraSourceEntity();
        source.setName(CameraSourceRules.text(input.name(), 100, true));
        source.setConnectionCategory(category);
        source.setAdapterType(input.adapterType());
        source.setVendorHint(CameraSourceRules.text(input.vendorHint(), 128, false));
        source.setRtspPort(CameraStreamProtocol.supports(input.adapterType()) ? null : mediaPort);
        if (input.networkPolicyKey() != null) rules.policy(input.networkPolicyKey());
        source.setNetworkPolicyKey(input.networkPolicyKey());
        source.setEnabled(input.enabled() == null || input.enabled());
        source.setRemark(CameraSourceRules.text(input.remark(), 500, false));
        source.setVersion(0L);
        source.setCreatedAt(now());
        source.setUpdatedAt(source.getCreatedAt());
        source.setCreatedBy(actor.userId());
        source.setUpdatedBy(actor.userId());
        sources.insert(source);
        String purpose = endpointStore.endpointPurpose(source, input.endpoints().getFirst());
        CameraCredentialEntity credential = null;
        if (input.credentials() != null && !input.credentials().isEmpty())
            credential =
                    endpointStore.saveCredential(
                            source.getId(), null, input.credentials().getFirst(), false, purpose);
        endpointStore.saveEndpoint(source, null, input.endpoints().getFirst(), credential);
        audit.record(
                actor.userId(),
                "CAMERA_SOURCE",
                source.getId(),
                "CAMERA_SOURCE_CREATE",
                "SUCCESS",
                null,
                context,
                Map.of("name", source.getName()));
        return Map.of("sourceId", source.getId().toString(), "version", "0");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> update(
            String id, CameraSourceUpdateDto input, AuditContextDto context) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        long sourceId = DecimalInput.id(id, "sourceId");
        long version = DecimalInput.version(input.getVersion(), "version");
        var source = queries.requireSource(sourceId);
        checkVersion(source, version, false);
        var endpoint = queries.endpoint(sourceId);
        if (endpoint == null) throw BusinessException.error(ErrorCode.CONFLICT);
        String purpose = endpoint.getPurpose();
        boolean editable =
                CameraSourceRules.endpointEditable(
                        source,
                        endpoint,
                        sources.channelCount(sourceId) > 0,
                        sources.boundChannelCount(sourceId) > 0);
        boolean enabling = applySourceFieldUpdates(sourceId, source, input, purpose, editable);
        var credChange = applyCredentialChanges(sourceId, input, purpose);
        applyEndpointChanges(
                source,
                endpoint,
                input,
                editable,
                enabling,
                credChange.credential(),
                credChange.remove());
        if (credChange.remove()) endpointStore.deleteCredential(credChange.credential());
        source.setVersion(VersionCounter.next(version));
        source.setUpdatedAt(now());
        source.setUpdatedBy(actor.userId());
        // Explicit sets preserve nullable remark and make the aggregate CAS visible.
        int changed =
                sources.update(
                        null,
                        new LambdaUpdateWrapper<CameraSourceEntity>()
                                .eq(CameraSourceEntity::getId, sourceId)
                                .eq(CameraSourceEntity::getVersion, version)
                                .set(CameraSourceEntity::getName, source.getName())
                                .set(CameraSourceEntity::getRemark, source.getRemark())
                                .set(CameraSourceEntity::getAdapterType, source.getAdapterType())
                                .set(CameraSourceEntity::getVendorHint, source.getVendorHint())
                                .set(CameraSourceEntity::getEnabled, source.getEnabled())
                                .set(CameraSourceEntity::getRtspPort, source.getRtspPort())
                                .set(
                                        CameraSourceEntity::getNetworkPolicyKey,
                                        source.getNetworkPolicyKey())
                                .set(CameraSourceEntity::getVersion, source.getVersion())
                                .set(CameraSourceEntity::getUpdatedAt, source.getUpdatedAt())
                                .set(CameraSourceEntity::getUpdatedBy, actor.userId()));
        if (changed != 1) throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        audit.record(
                actor.userId(),
                "CAMERA_SOURCE",
                sourceId,
                "CAMERA_SOURCE_UPDATE",
                "SUCCESS",
                null,
                context,
                Map.of("name", source.getName()));
        return queries.view(source);
    }

    private boolean applySourceFieldUpdates(
            long sourceId,
            CameraSourceEntity source,
            CameraSourceUpdateDto input,
            String purpose,
            boolean editable) {
        if (input.hasAdapterType()) {
            if (!"DEVICE_HTTP".equals(purpose) || !editable)
                throw BusinessException.error(ErrorCode.CONFLICT);
            category("DEVICE", input.getAdapterType());
            source.setAdapterType(input.getAdapterType());
        }
        if (input.hasVendorHint())
            source.setVendorHint(CameraSourceRules.text(input.getVendorHint(), 128, false));
        if (input.getRtspPort() != null) {
            if (CameraStreamProtocol.supports(source.getAdapterType()))
                throw CameraSourceRules.invalid();
            CameraNetworkPolicy.port(input.getRtspPort());
            source.setRtspPort(input.getRtspPort());
        }
        boolean enabling =
                Boolean.TRUE.equals(input.getEnabled())
                        && !Boolean.TRUE.equals(source.getEnabled());
        if (input.getName() != null)
            source.setName(CameraSourceRules.text(input.getName(), 100, true));
        if (input.hasRemark())
            source.setRemark(CameraSourceRules.text(input.getRemark(), 500, false));
        if (input.getEnabled() != null) source.setEnabled(input.getEnabled());
        if (input.getNetworkPolicyKey() != null) {
            rules.policy(input.getNetworkPolicyKey());
            source.setNetworkPolicyKey(input.getNetworkPolicyKey());
            var explicit =
                    locators.selectList(
                            new LambdaQueryWrapper<CameraLocatorEntity>()
                                    .eq(CameraLocatorEntity::getSourceId, sourceId)
                                    .eq(CameraLocatorEntity::getLocatorKind, "RTSP"));
            for (var locator : explicit) {
                try {
                    var c =
                            RtspStreamLocatorAdapter.configuration(
                                    CameraLocatorConfiguration.read(crypto, locator));
                    if ("EXPLICIT".equals(c.hostMode()))
                        rules.host(c.host(), source.getNetworkPolicyKey());
                } catch (CameraAdapterException ex) {
                    throw BusinessException.error(ErrorCode.CONFLICT);
                }
            }
        }
        return enabling;
    }

    private CredentialChange applyCredentialChanges(
            long sourceId, CameraSourceUpdateDto input, String purpose) {
        var credential = endpointStore.credential(sourceId);
        var upserts = input.getCredentialsUpsert();
        var removes = input.getCredentialsRemove();
        if (upserts != null && upserts.size() > 1
                || removes != null
                        && (removes.size() > 1
                                || removes.stream().anyMatch(p -> !purpose.equals(p))))
            throw CameraSourceRules.invalid();
        boolean remove = removes != null && !removes.isEmpty();
        if (upserts != null && !upserts.isEmpty()) {
            if (remove) throw CameraSourceRules.invalid();
            var command = upserts.getFirst();
            if (command == null) throw CameraSourceRules.invalid();
            boolean clear =
                    command.username() != null && "CLEAR".equals(command.username().action());
            if (clear) {
                if (!purpose.equals(command.purpose())
                        || command.username().value() != null
                        || command.password() == null
                        || !"CLEAR".equals(command.password().action())
                        || command.password().value() != null) throw CameraSourceRules.invalid();
                remove = true;
            } else {
                credential =
                        endpointStore.saveCredential(sourceId, credential, command, true, purpose);
            }
        }
        return new CredentialChange(credential, remove);
    }

    private void applyEndpointChanges(
            CameraSourceEntity source,
            CameraEndpointEntity endpoint,
            CameraSourceUpdateDto input,
            boolean editable,
            boolean enabling,
            CameraCredentialEntity credential,
            boolean remove) {
        if (input.getEndpointsRemove() != null && !input.getEndpointsRemove().isEmpty())
            throw CameraSourceRules.invalid();
        var endpointCommands = input.getEndpointsUpsert();
        if (endpointCommands != null && endpointCommands.size() > 1)
            throw CameraSourceRules.invalid();
        if (!editable && endpointCommands != null && !endpointCommands.isEmpty()) {
            var next = endpointCommands.getFirst();
            if (next == null) throw CameraSourceRules.invalid();
            if (!Objects.equals(next.host(), endpoint.getHost())
                    || !Objects.equals(next.port(), endpoint.getPort())
                    || !Objects.equals(next.scheme(), endpoint.getScheme())
                    || !Objects.equals(next.basePath(), endpoint.getBasePath()))
                throw BusinessException.error(ErrorCode.CONFLICT);
        }
        if (endpointCommands != null && !endpointCommands.isEmpty()) {
            endpointStore.saveEndpoint(
                    source, endpoint, endpointCommands.getFirst(), remove ? null : credential);
        } else {
            if (remove && endpoint.getCredentialId() != null) throw CameraSourceRules.invalid();
            if (input.getNetworkPolicyKey() != null || enabling)
                endpointStore.storedEndpointHost(source, endpoint.getPurpose(), endpoint.getHost());
        }
    }

    /** Creates an internal connection aggregate in the caller's asset transaction, without IO. */
    @Transactional(propagation = Propagation.MANDATORY)
    public CameraSourceEntity createManualDevice(
            CameraManualConnectionDto connection,
            String name,
            CameraAccessService.Actor actor,
            AuditContextDto context) {
        access.requireSuper(actor);
        if (connection == null
                || (connection.username() == null) != (connection.password() == null))
            throw CameraSourceRules.invalid();
        String scheme = connection.scheme() == null ? "http" : connection.scheme();
        int port = connection.port() == null ? 80 : connection.port();
        boolean anonymous = connection.username() == null;
        var creds =
                anonymous
                        ? List.<CameraSourceWriteDto.Credential>of()
                        : List.of(
                                new CameraSourceWriteDto.Credential(
                                        "DEVICE_HTTP",
                                        new SecretWrite("REPLACE", connection.username()),
                                        new SecretWrite("REPLACE", connection.password())));
        var endpoint =
                new CameraSourceWriteDto.Endpoint(
                        "DEVICE_HTTP",
                        scheme,
                        connection.host(),
                        port,
                        "",
                        anonymous ? "NONE" : "DRIVER_NEGOTIATED",
                        anonymous ? null : "DEVICE_HTTP",
                        "SYSTEM_CA");
        String sourceName =
                name.codePointCount(0, name.length()) > 100
                        ? name.substring(0, name.offsetByCodePoints(0, 100))
                        : name;
        var result =
                insertSource(
                        new CameraSourceWriteDto(
                                null,
                                sourceName,
                                connection.adapterType(),
                                null,
                                true,
                                null,
                                creds,
                                List.of(endpoint),
                                "DEVICE",
                                connection.vendorHint()),
                        actor,
                        context,
                        null);
        return queries.requireSource(Long.parseLong(result.get("sourceId").toString()));
    }

    private String category(String supplied, String type) {
        if (supplied == null) {
            if (type == null) throw CameraSourceRules.invalid();
            if (adapters.supportsCategory(type, "DEVICE")) supplied = "DEVICE";
            else if (adapters.supportsCategory(type, "PLATFORM")) supplied = "PLATFORM";
            else if (adapters.supportsCategory(type, "RTSP")) supplied = "RTSP";
            else if (adapters.supportsCategory(type, "STREAM")) supplied = "STREAM";
        }
        if (supplied == null
                || !Set.of("DEVICE", "PLATFORM", "RTSP", "STREAM").contains(supplied)
                || (type == null
                        ? !"DEVICE".equals(supplied)
                        : !adapters.supportsCategory(type, supplied)))
            throw CameraSourceRules.invalid();
        return supplied;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String id, String version, AuditContextDto context) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        long sourceId = DecimalInput.id(id, "sourceId");
        var source = queries.requireSource(sourceId);
        checkVersion(source, DecimalInput.version(version, "version"), true);
        if (sources.channelCount(sourceId) > 0 || sources.deviceCount(sourceId) > 0)
            throw BusinessException.error(ErrorCode.CONFLICT);
        deleteSource(source, actor, context);
    }

    public CameraSourceEntity lockForAssetDelete(long sourceId) {
        var source =
                sources.selectOne(
                        new LambdaQueryWrapper<CameraSourceEntity>()
                                .eq(CameraSourceEntity::getId, sourceId)
                                .last("FOR UPDATE"));
        if (source == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return source;
    }

    public boolean isExclusiveToAsset(long sourceId, long channelCount, boolean identifiedDevice) {
        return sources.channelCount(sourceId) == channelCount
                && sources.deviceCount(sourceId) == (identifiedDevice ? 1 : 0);
    }

    public void deleteSource(CameraSourceEntity source, Actor actor, AuditContextDto context) {
        long sourceId = source.getId();
        endpointStore.deleteForSource(sourceId);
        if (sources.deleteById(sourceId) != 1)
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        audit.record(
                actor.userId(),
                "CAMERA_SOURCE",
                sourceId,
                "CAMERA_SOURCE_DELETE",
                "SUCCESS",
                null,
                context,
                Map.of("name", source.getName()));
    }

    public CameraSourceEntity requireManualSource(long id, Long expectedVersion) {
        var source = requireArchiveSource(id, expectedVersion);
        if (!CameraStreamProtocol.supports(source.getAdapterType()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        rules.policy(source.getNetworkPolicyKey());
        return source;
    }

    public CameraSourceEntity requireArchiveSource(long id, Long expectedVersion) {
        var source = queries.requireSource(id);
        if (!Boolean.TRUE.equals(source.getEnabled()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        if (expectedVersion != null) checkVersion(source, expectedVersion, false);
        return source;
    }

    /** An explicit source ID is the only reuse operation; discovery never edits its credentials. */
    public CameraConnection resolveConnection(CameraConnection input) {
        if (input == null) throw CameraSourceRules.invalid();
        if (input.sourceId() == null) {
            if (input.sourceVersion() != null) throw CameraSourceRules.invalid();
            return input;
        }
        var source = queries.requireSource(DecimalInput.id(input.sourceId(), "sourceId"));
        checkVersion(source, DecimalInput.version(input.sourceVersion(), "sourceVersion"), false);
        if (!Boolean.TRUE.equals(source.getEnabled()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        var endpoint = queries.endpoint(source.getId());
        if (endpoint == null) throw BusinessException.error(ErrorCode.CONFLICT);
        var decrypted = endpointStore.decryptForEndpoint(source.getId(), endpoint);
        boolean manualUnbound =
                "DEVICE_HTTP".equals(endpoint.getPurpose())
                        && sources.boundChannelCount(source.getId()) == 0;
        String method = source.getAdapterType();
        if (manualUnbound) {
            method = input.method() == null ? (method == null ? "AUTO" : method) : input.method();
            if (!"AUTO".equals(method) && !adapters.supportsCategory(method, "DEVICE"))
                throw CameraSourceRules.invalid();
        } else if (method == null
                || input.method() != null
                        && !"AUTO".equals(input.method())
                        && !method.equals(input.method())) throw CameraSourceRules.invalid();
        sameOptional(input.host(), endpoint.getHost());
        sameOptional(input.port(), endpoint.getPort());
        sameOptional(input.scheme(), endpoint.getScheme());
        sameOptional(input.username(), decrypted.username());
        sameOptional(input.password(), decrypted.password());
        String policy = source.getNetworkPolicyKey();
        if (policy == null) policy = input.networkPolicyKey();
        else sameOptional(input.networkPolicyKey(), policy);
        policy = properties.defaultNetworkPolicyKey(policy);
        int mediaPort =
                CameraStreamProtocol.supports(source.getAdapterType())
                        ? endpoint.getPort()
                        : source.getRtspPort() == null ? 554 : source.getRtspPort();
        sameOptional(input.rtspPort(), mediaPort);
        boolean rtsp = CameraStreamProtocol.supports(source.getAdapterType());
        if (CameraStreamProtocol.stream(method) && input.rtspUrls() != null
                || "RTSP".equals(method) && input.streamUrls() != null)
            throw CameraSourceRules.invalid();
        if (!rtsp) {
            sameOptional(input.name(), source.getName());
            if (input.rtspUrls() != null && !input.rtspUrls().isEmpty())
                throw CameraSourceRules.invalid();
            if (input.streamUrls() != null) throw CameraSourceRules.invalid();
        }
        rules.host(endpoint.getHost(), policy);
        return new CameraConnection(
                method,
                rtsp ? input.name() : source.getName(),
                endpoint.getHost(),
                endpoint.getPort(),
                endpoint.getScheme(),
                decrypted.username(),
                decrypted.password(),
                mediaPort,
                policy,
                input.sourceId(),
                input.sourceVersion(),
                "RTSP".equals(method) ? input.rtspUrls() : null,
                input.pageNumber(),
                input.pageSize(),
                input.regionIndexCode(),
                input.includeSubRegions(),
                CameraStreamProtocol.stream(method) ? input.streamUrls() : null);
    }

    private static void sameOptional(Object input, Object saved) {
        if (input != null && !Objects.equals(input, saved)) throw CameraSourceRules.invalid();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public CameraSourceEntity createImported(
            CameraConnection connection,
            String adapterType,
            CameraAccessService.Actor actor,
            AuditContextDto context) {
        access.requireSuper(actor);
        if (connection.sourceId() != null) {
            var resolved = resolveConnection(connection);
            long sourceId = DecimalInput.id(connection.sourceId(), "sourceId");
            if ("DEVICE_HTTP".equals(queries.endpoint(sourceId).getPurpose())) {
                if (!"AUTO".equals(resolved.method()) && !adapterType.equals(resolved.method()))
                    throw CameraSourceRules.invalid();
                return bindImportedAdapter(
                        sourceId,
                        adapterType,
                        DecimalInput.version(connection.sourceVersion(), "sourceVersion"),
                        resolved.networkPolicyKey(),
                        actor,
                        context);
            }
            if (!adapterType.equals(resolved.method())) throw CameraSourceRules.invalid();
            return queries.requireSource(sourceId);
        }
        String purpose = endpointStore.purpose(adapterType);
        boolean anonymous =
                !adapters.supportsCategory(adapterType, "PLATFORM")
                        && connection.username() == null;
        var credential =
                anonymous
                        ? List.<CameraSourceWriteDto.Credential>of()
                        : List.of(
                                new CameraSourceWriteDto.Credential(
                                        purpose,
                                        new SecretWrite("REPLACE", connection.username()),
                                        new SecretWrite("REPLACE", connection.password())));
        var endpoint =
                new CameraSourceWriteDto.Endpoint(
                        purpose,
                        connection.scheme(),
                        connection.host(),
                        connection.port(),
                        endpointStore.basePath(adapterType),
                        anonymous ? "NONE" : "DRIVER_NEGOTIATED",
                        anonymous ? null : purpose,
                        "SYSTEM_CA");
        var result =
                insertSource(
                        new CameraSourceWriteDto(
                                null,
                                connection.name(),
                                adapterType,
                                connection.networkPolicyKey(),
                                true,
                                null,
                                credential,
                                List.of(endpoint)),
                        actor,
                        context,
                        connection.rtspPort() == null ? 554 : connection.rtspPort());
        return queries.requireSource(Long.parseLong(result.get("sourceId").toString()));
    }

    /** Explicit import binds a registered device driver, retaining credential purpose and AAD. */
    @Transactional(propagation = Propagation.MANDATORY)
    public CameraSourceEntity bindImportedAdapter(
            long sourceId,
            String observedType,
            Long expectedVersion,
            String networkPolicyKey,
            CameraAccessService.Actor actor,
            AuditContextDto context) {
        access.requireSuper(actor);
        var source = requireArchiveSource(sourceId, expectedVersion);
        var endpoint = queries.endpoint(sourceId);
        if (!"DEVICE".equals(source.getConnectionCategory())
                || endpoint == null
                || !"DEVICE_HTTP".equals(endpoint.getPurpose())
                || !adapters.supportsCategory(observedType, "DEVICE"))
            throw CameraSourceRules.invalid();
        rules.host(endpoint.getHost(), networkPolicyKey);
        if (source.getNetworkPolicyKey() != null)
            sameOptional(networkPolicyKey, source.getNetworkPolicyKey());
        boolean changedType = !Objects.equals(source.getAdapterType(), observedType);
        if (!changedType && Objects.equals(source.getNetworkPolicyKey(), networkPolicyKey))
            return source;
        if (changedType && sources.boundChannelCount(sourceId) > 0)
            throw BusinessException.error(ErrorCode.CONFLICT);
        long version = source.getVersion();
        source.setAdapterType(observedType);
        source.setNetworkPolicyKey(networkPolicyKey);
        source.setVersion(VersionCounter.next(version));
        source.setUpdatedAt(now());
        source.setUpdatedBy(actor.userId());
        if (sources.update(
                        null,
                        new LambdaUpdateWrapper<CameraSourceEntity>()
                                .eq(CameraSourceEntity::getId, sourceId)
                                .eq(CameraSourceEntity::getVersion, version)
                                .set(CameraSourceEntity::getAdapterType, observedType)
                                .set(CameraSourceEntity::getNetworkPolicyKey, networkPolicyKey)
                                .set(CameraSourceEntity::getVersion, source.getVersion())
                                .set(CameraSourceEntity::getUpdatedAt, source.getUpdatedAt())
                                .set(CameraSourceEntity::getUpdatedBy, actor.userId()))
                != 1) throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        audit.record(
                actor.userId(),
                "CAMERA_SOURCE",
                sourceId,
                "CAMERA_SOURCE_UPDATE",
                "SUCCESS",
                null,
                context,
                Map.of("name", source.getName()));
        return source;
    }

    public String endpointPurpose(long sourceId) {
        var endpoint = queries.endpoint(sourceId);
        if (endpoint == null) throw BusinessException.error(ErrorCode.CONFLICT);
        return endpoint.getPurpose();
    }

    private static void checkVersion(CameraSourceEntity source, long expected, boolean deletion) {
        if (source.getVersion() != expected)
            throw BusinessException.error(
                    deletion ? ErrorCode.PRECONDITION_FAILED : ErrorCode.VERSION_CONFLICT);
    }

    private LocalDateTime now() {
        return PlatformTime.now(clock);
    }
}

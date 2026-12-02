package com.streamfusion.platform.camera.source;

import com.streamfusion.platform.camera.access.model.CameraConnection;
import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.camera.source.mapper.CameraSourceMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 解析与校验复用已有接入源（Source）时的连接参数，并在不泄露凭据的前提下合并目标协议配置。 */
@Component
@RequiredArgsConstructor
class CameraSourceConnectionResolver {
    private final CameraSourceMapper sources;
    private final CameraSourceQueries queries;
    private final CameraSourceEndpointStore endpointStore;
    private final CameraAccessAdapterRegistry adapters;
    private final CameraNetworkPolicy rules;

    CameraConnection resolve(CameraConnection input) {
        if (input == null) throw CameraSourceRules.invalid();
        if (input.sourceId() == null) {
            if (input.sourceVersion() != null) throw CameraSourceRules.invalid();
            return input;
        }
        var source = queries.requireSource(DecimalInput.id(input.sourceId(), "sourceId"));
        CameraSourceService.checkVersion(
                source, DecimalInput.version(input.sourceVersion(), "sourceVersion"), false);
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
        policy = rules.resolvePolicy(policy, List.of(endpoint.getHost()));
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

    static void sameOptional(Object input, Object saved) {
        if (input != null && !Objects.equals(input, saved)) throw CameraSourceRules.invalid();
    }
}

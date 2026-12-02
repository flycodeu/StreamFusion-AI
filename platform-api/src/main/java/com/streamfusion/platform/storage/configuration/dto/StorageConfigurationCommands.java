package com.streamfusion.platform.storage.configuration.dto;

import com.streamfusion.platform.common.crypto.SecretWrite;
import java.util.List;

public final class StorageConfigurationCommands {
    private StorageConfigurationCommands() {}

    public record Scope(String bucket, String prefix, String displayName, String probePrefix) {}

    public record Instance(
            String name,
            String endpoint,
            String region,
            String networkPolicyKey,
            String metricsEndpoint,
            String managementUrl,
            String remark,
            SecretWrite accessKey,
            SecretWrite secretKey,
            List<Scope> scopes,
            Long version,
            String idempotencyKey) {
        @Override
        public String toString() {
            return "StorageInstanceCommand[redacted]";
        }
    }

    public record WriteState(
            Long version, boolean writeEnabled, boolean clearDefault, Long defaultVersion) {}

    public record DefaultTarget(
            Long version, Long scopeId, Long instanceVersion, Long scopeVersion) {}

    public record ScopeEdit(
            Long version,
            Long instanceVersion,
            String displayName,
            String probePrefix,
            String managementMode) {}
}

package com.streamfusion.platform.algorithm.task.config;

import jakarta.annotation.PostConstruct;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "platform.algorithm")
@Getter
@Setter
public class AlgorithmNodeProperties {
    private Map<String, String> nodeTokens = Map.of();
    private Set<String> credentialedStreamNodes = Set.of();
    private boolean reconcileEnabled = true;
    private long reconcileIntervalMs = 15000L;

    /** A persisted decision (including false) takes precedence over the deployment default. */
    public boolean allowsCredentialedStream(String nodeId, Boolean profileSetting) {
        return profileSetting != null ? profileSetting : credentialedStreamNodes.contains(nodeId);
    }

    @PostConstruct
    void validate() {
        if (nodeTokens.size() > 100
                || new HashSet<>(nodeTokens.values()).size() != nodeTokens.size()
                || nodeTokens.entrySet().stream()
                        .anyMatch(
                                e ->
                                        !e.getKey().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
                                                || !e.getValue().matches("[!-~]{32,256}")))
            throw new IllegalStateException("Invalid algorithm node credentials");
        if (credentialedStreamNodes.size() > 100
                || credentialedStreamNodes.stream()
                        .anyMatch(
                                id -> id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")))
            throw new IllegalStateException("Invalid node in credentialed stream configuration");
        credentialedStreamNodes = Set.copyOf(credentialedStreamNodes);
        nodeTokens = Map.copyOf(nodeTokens);
    }
}

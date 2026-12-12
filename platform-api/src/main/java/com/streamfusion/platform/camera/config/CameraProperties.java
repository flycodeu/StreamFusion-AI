package com.streamfusion.platform.camera.config;

import com.streamfusion.platform.common.crypto.CryptoKeyRing;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Deployment-owned keys and destination policies. Empty configuration disables camera writes. */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "platform.camera")
public class CameraProperties implements CryptoKeyRing {
    private String activeKeyId = "";
    private Map<String, String> keys = new LinkedHashMap<>();
    private Map<String, NetworkPolicy> networkPolicies = new LinkedHashMap<>();
    private Tls tls = new Tls();

    /** Only destination constraints affect a connection. Labels and list order do not. */
    public Map<String, List<String>> networkRules(String key) {
        var policy = networkPolicies.get(key);
        if (policy == null) return Map.of();
        return Map.of(
                "cidrs", policy.getCidrs().stream().distinct().sorted().toList(),
                "hosts", policy.getHosts().stream().distinct().sorted().toList());
    }

    /** Public option labels only; destination rules remain server-side. */
    public List<Map<String, String>> networkPolicyOptions() {
        return networkPolicies.entrySet().stream()
                .map(
                        entry ->
                                Map.of(
                                        "key",
                                        entry.getKey(),
                                        "name",
                                        entry.getValue().getName() == null
                                                ? entry.getKey()
                                                : entry.getValue().getName()))
                .toList();
    }

    @Getter
    @Setter
    public static class NetworkPolicy {
        private String name;
        private List<String> cidrs = List.of();
        private List<String> hosts = List.of();
    }

    /** Deployment-owned private CA certificates merged with the JVM default trust store. */
    @Getter
    @Setter
    public static class Tls {
        private List<String> caCertFiles = List.of();
    }
}

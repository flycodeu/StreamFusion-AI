package com.streamfusion.platform.algorithm.catalog.config;

import jakarta.annotation.PostConstruct;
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
public class ScenarioContracts {
    private Map<String, String> scenarioContracts =
            Map.of(
                    "fire_detect",
                    "standard-1",
                    "helmet_missing",
                    "standard-1",
                    "phone_playing",
                    "standard-1");

    @PostConstruct
    void validate() {
        if (scenarioContracts.entrySet().stream()
                .anyMatch(
                        e ->
                                !e.getKey().matches("[a-z][a-z0-9_]{0,63}")
                                        || !Set.of("standard-1", "none-1").contains(e.getValue())))
            throw new IllegalStateException("Invalid algorithm scenario contract");
        scenarioContracts = Map.copyOf(scenarioContracts);
    }
}

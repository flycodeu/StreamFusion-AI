package com.streamfusion.platform.algorithm.task.service.impl;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Object locations are configured by the platform operator per authenticated node. */
@Validated
@ConfigurationProperties(prefix = "platform.algorithm.result-media")
public record ResultMediaLocations(Map<String, @jakarta.validation.Valid Location> nodes) {
    public ResultMediaLocations {
        nodes = nodes == null ? Map.of() : Map.copyOf(nodes);
    }

    public record Location(
            @Positive long instanceId,
            @NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") String bucket) {}
}

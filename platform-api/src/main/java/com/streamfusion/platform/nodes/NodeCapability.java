package com.streamfusion.platform.nodes;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

@JsonIgnoreProperties(ignoreUnknown = true)
public record NodeCapability(
        @Positive long sequence,
        @NotNull Instant sampledAt,
        @NotNull RuntimeState runtimeState,
        @Size(max = 64) List<@NotNull @Valid Model> models,
        @PositiveOrZero Integer runningTasks,
        @Size(max = 32) String runtimeMode,
        AdmissionStatus admissionStatus,
        @Min(1) @Max(10000) Integer maxTasks,
        @Valid Resources resources,
        @Size(max = 256)
                Map<@Pattern(regexp = "[a-z][a-z0-9_]{0,63}") String, @NotNull Boolean>
                        scenarioTracking,
        Boolean alarmVideo) {

    public NodeCapability(
            long sequence,
            Instant sampledAt,
            RuntimeState runtimeState,
            List<Model> models,
            Integer runningTasks) {
        this(
                sequence,
                sampledAt,
                runtimeState,
                models,
                runningTasks,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    public enum RuntimeState {
        ONLINE,
        UNAVAILABLE
    }

    public enum AdmissionStatus {
        AVAILABLE,
        DEGRADED,
        SATURATED,
        UNAVAILABLE
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Model(
            @NotBlank @Pattern(regexp = "[a-zA-Z0-9_.-]{1,64}") String code,
            @NotBlank @Size(max = 96) String name,
            @NotNull @Size(max = 64)
                    Set<@NotNull @Pattern(regexp = "[a-z][a-z0-9_]{0,63}") String> scenarios) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Resources(
            @DecimalMin("0.0") @DecimalMax("100.0") Double cpuPercent,
            @Min(1) @Max(4096) Integer cpuCores,
            @PositiveOrZero Integer memoryUsedMiB,
            @PositiveOrZero Integer memoryTotalMiB,
            @DecimalMin("0.0") @DecimalMax("100.0") Double memoryPercent,
            @PositiveOrZero Integer diskFreeMiB,
            @PositiveOrZero Integer diskTotalMiB,
            @DecimalMin("0.0") @DecimalMax("100.0") Double diskPercent,
            @Min(0) @Max(64) Integer gpuCount,
            @Size(max = 128) String gpuName,
            @DecimalMin("0.0") @DecimalMax("100.0") Double gpuPercent,
            @PositiveOrZero Integer vramUsedMiB,
            @PositiveOrZero Integer vramTotalMiB,
            @DecimalMin("0.0") @DecimalMax("100.0") Double vramPercent,
            @DecimalMin("-50.0") @DecimalMax("200.0") Double gpuTempC) {}

    @com.fasterxml.jackson.annotation.JsonIgnore
    @AssertTrue(message = "模型与运行数必须与 Runtime 状态一致")
    public boolean isConsistent() {
        if (runtimeState == RuntimeState.UNAVAILABLE)
            return models == null && runningTasks == null && scenarioTracking == null;
        return models != null
                && runningTasks != null
                && models.stream().allMatch(java.util.Objects::nonNull)
                && models.stream().map(Model::code).distinct().count() == models.size();
    }
}

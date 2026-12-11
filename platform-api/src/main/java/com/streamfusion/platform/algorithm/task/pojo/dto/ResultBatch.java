package com.streamfusion.platform.algorithm.task.pojo.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Each item is validated separately so an invalid event cannot reject its neighbors. */
public record ResultBatch(
        @NotNull @Pattern(regexp = "2\\.0") String schemaVersion,
        @NotEmpty @Size(max = 32) List<JsonNode> items) {
    public sealed interface Item permits Open, Update {
        UUID eventId();

        int revision();

        String operation();

        Evidence evidence();
    }

    public record Open(
            @NotNull UUID eventId,
            @Min(1) @Max(1) int revision,
            @NotNull @Pattern(regexp = "OPEN") String operation,
            @NotBlank @Size(max = 19) String taskId,
            @NotBlank @Size(max = 19) String cameraId,
            @NotBlank @Size(max = 19) String assignmentId,
            @Positive long assignmentEpoch,
            @Positive long taskVersion,
            @NotBlank @Size(max = 64) String runId,
            @NotBlank @Size(max = 64) String bindingId,
            @NotBlank @Size(max = 64) String scenarioCode,
            @NotBlank @Size(max = 64) String reasonCode,
            @Pattern(regexp = "ALARM|RECOGNITION") String resultKind,
            JsonNode output,
            @NotBlank @Size(max = 128) String subjectKey,
            @NotNull Instant observedAt,
            @NotNull @Pattern(regexp = "NODE_OBSERVED") String timeSource,
            @DecimalMin("0") @DecimalMax("1") Double confidence,
            @Size(max = 128) String modelCode,
            @Pattern(regexp = "[a-f0-9]{64}") String modelSha256,
            @Positive int sourceWidth,
            @Positive int sourceHeight,
            @NotNull @PositiveOrZero Integer totalBoxCount,
            @NotNull @Size(max = 16) List<@NotNull @Valid Box> boxes,
            @NotNull @Valid Evidence evidence)
            implements Item {}

    public record Box(
            @NotBlank @Size(max = 64) String labelCode,
            @DecimalMin("0") @DecimalMax("1") Double confidence,
            @NotNull @Size(min = 4, max = 4)
                    List<@NotNull @DecimalMin("0") @DecimalMax("1") Double> xyxy) {}

    public record Update(
            @NotNull UUID eventId,
            @Min(2) @Max(3) int revision,
            @NotNull @Pattern(regexp = "EVIDENCE_UPDATE") String operation,
            @NotNull @Valid Evidence evidence)
            implements Item {}

    public record Evidence(@NotNull @Valid Annotation annotated) {}

    public record Annotation(
            @NotNull @Pattern(regexp = "PENDING|DISABLED|READY|MISSING") String state,
            UUID evidenceId,
            @Positive @Max(16777216) Long sizeBytes,
            @Pattern(regexp = "[a-f0-9]{64}") String sha256,
            @Pattern(regexp = "[A-Za-z0-9_.-]{1,64}") String errorCode,
            @Size(max = 512) String objectKey) {}

    public record Ack(
            int index,
            String eventId,
            Integer revision,
            String status,
            String code,
            Instant receivedAt) {}

    public record Replied(List<Ack> items) {}
}

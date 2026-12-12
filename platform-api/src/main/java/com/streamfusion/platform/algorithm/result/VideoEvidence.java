package com.streamfusion.platform.algorithm.result;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.storage.objects.model.StorageObjectLocation;
import jakarta.validation.constraints.*;
import java.util.UUID;

/** One immutable video receipt per alarm. Only the public view leaves the platform. */
public record VideoEvidence(
        Report report, Long instanceId, String bucket, String etag, String objectVersionId) {

    public static final int MAX_BYTES = 32 * 1024 * 1024;
    public static final String CONTENT_TYPE = "video/mp4";

    public record Report(
            @NotNull @Pattern(regexp = "1\\.0") String schemaVersion,
            @NotNull UUID eventId,
            @NotNull UUID runId,
            @NotBlank @Size(max = 64) String bindingId,
            @NotNull UUID evidenceId,
            @NotNull @Pattern(regexp = "READY|PARTIAL|MISSING") String state,
            @NotNull @Min(0) @Max(300000) Integer preMs,
            @NotNull @Min(0) @Max(300000) Integer postMs,
            @Positive @Max(MAX_BYTES) Integer sizeBytes,
            @Pattern(regexp = "[0-9a-f]{64}") String sha256,
            @Pattern(regexp = "[A-Z][A-Z0-9_]{0,63}") String errorCode) {

        public boolean missing() {
            return "MISSING".equals(state);
        }

        public boolean matches(int before, int after) {
            if (before < 0 || after < 0 || before + after <= 0 || preMs > before || postMs > after)
                return false;
            if (missing())
                return preMs + postMs == 0
                        && sizeBytes == null
                        && sha256 == null
                        && errorCode != null;
            if (preMs + postMs == 0 || sizeBytes == null || sha256 == null) return false;
            return "READY".equals(state)
                    ? preMs == before && postMs == after && errorCode == null
                    : preMs < before || postMs < after;
        }

        public String key() {
            return "videos/" + eventId + "/" + evidenceId + ".mp4";
        }
    }

    public record Ack(UUID eventId, UUID evidenceId, String status, String code) {}

    public record View(
            UUID evidenceId,
            String state,
            int preMs,
            int postMs,
            Integer sizeBytes,
            String errorCode,
            String url) {}

    public View view() {
        return new View(
                report.evidenceId(),
                report.state(),
                report.preMs(),
                report.postMs(),
                report.sizeBytes(),
                report.errorCode(),
                report.missing() ? null : "/api/algorithm/events/" + report.eventId() + "/video");
    }

    public StorageObjectLocation location() {
        return new StorageObjectLocation(instanceId, bucket, report.key());
    }

    static VideoEvidence read(ObjectMapper json, String raw, UUID eventId) {
        try {
            var stored = json.readValue(raw, VideoEvidence.class);
            if (stored == null || !stored.validFor(eventId))
                throw BusinessException.error(ErrorCode.STORAGE_OBJECT_CHANGED);
            return stored;
        } catch (JsonProcessingException ex) {
            throw BusinessException.error(ErrorCode.STORAGE_OBJECT_CHANGED);
        }
    }

    private boolean validFor(UUID eventId) {
        if (report == null
                || !eventId.equals(report.eventId())
                || report.evidenceId() == null
                || report.preMs() == null
                || report.postMs() == null) return false;
        if (report.missing()) return report.errorCode() != null && report.sizeBytes() == null;
        return ("READY".equals(report.state()) || "PARTIAL".equals(report.state()))
                && report.sizeBytes() != null
                && report.sizeBytes() > 0
                && report.sizeBytes() <= MAX_BYTES
                && report.sha256() != null
                && report.sha256().matches("[0-9a-f]{64}")
                && instanceId != null
                && instanceId > 0
                && bucket != null
                && !bucket.isBlank()
                && etag != null
                && !etag.isBlank();
    }
}

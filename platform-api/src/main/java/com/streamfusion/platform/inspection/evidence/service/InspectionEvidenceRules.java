package com.streamfusion.platform.inspection.evidence.service;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.inspection.evidence.dto.InspectionEvidenceCommands;
import com.streamfusion.platform.inspection.evidence.entity.InspectionEvidence;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;

/** Input validation, idempotency, checksum, and exception helpers for inspection evidence. */
final class InspectionEvidenceRules {
    static final long MAX_OBJECT_BYTES = 64L * 1024 * 1024;
    private static final Set<String> IMAGES = Set.of("image/jpeg", "image/png");
    private static final Set<String> VIDEOS = Set.of("video/x-matroska", "video/mp4");

    private InspectionEvidenceRules() {}

    static void validate(InspectionEvidenceCommands.Authorize input) {
        if (input == null
                || !identifier(input.requestId())
                || !identifier(input.evidenceId())
                || !identifier(input.runId())
                || !identifier(input.traceId())
                || input.assignmentEpoch() == null
                || input.assignmentEpoch() < 1
                || input.sizeBytes() == null
                || input.sizeBytes() < 1
                || input.sizeBytes() > MAX_OBJECT_BYTES
                || input.contentType() == null
                || input.contentType().length() > 128
                || !("IMAGE".equals(input.kind()) && IMAGES.contains(input.contentType())
                        || "VIDEO".equals(input.kind()) && VIDEOS.contains(input.contentType())))
            throw invalid();
        hex(input.checksumBase64());
    }

    static void validateComplete(InspectionEvidenceCommands.Complete input) {
        if (input == null
                || !identifier(input.requestId())
                || !identifier(input.evidenceId())
                || !identifier(input.runId())
                || !identifier(input.traceId())
                || input.assignmentEpoch() == null
                || input.assignmentEpoch() < 1
                || input.placementRevision() == null
                || input.placementRevision() < 1
                || input.status() == null
                || !Set.of("NOT_SENT", "PUT_ACCEPTED", "REJECTED", "UNKNOWN")
                        .contains(input.status())) throw invalid();
    }

    static void validateIdempotent(
            InspectionEvidence existing, InspectionEvidenceCommands.Authorize input) {
        if (!existing.getRunId().equals(input.runId())
                || !existing.getAssignmentEpoch().equals(input.assignmentEpoch())
                || !existing.getRequestId().equals(input.requestId())
                || !existing.getKind().equals(input.kind())
                || existing.getSizeBytes() != input.sizeBytes()
                || !existing.getContentType().equals(input.contentType())
                || !existing.getSha256().equals(hex(input.checksumBase64())))
            throw conflict("EVIDENCE_IDEMPOTENCY_CONFLICT");
    }

    static String objectKey(
            String prefix, String runId, String evidenceId, String kind, String contentType) {
        String suffix =
                "IMAGE".equals(kind)
                        ? "image/png".equals(contentType) ? ".png" : ".jpg"
                        : "video/x-matroska".equals(contentType) ? ".mkv" : ".mp4";
        String key = prefix + "inspections/" + runId + "/" + evidenceId + "/1" + suffix;
        if (key.getBytes(StandardCharsets.UTF_8).length > 1024
                || key.contains("%")
                || key.contains("\\")
                || Arrays.stream(key.split("/", -1))
                        .anyMatch(p -> p.isEmpty() || ".".equals(p) || "..".equals(p)))
            throw invalid();
        return key;
    }

    static String hex(String base64) {
        if (base64 == null) throw invalid();
        try {
            byte[] value = Base64.getDecoder().decode(base64);
            if (value.length != 32 || !Base64.getEncoder().encodeToString(value).equals(base64))
                throw invalid();
            return HexFormat.of().formatHex(value);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
    }

    static boolean identifier(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}");
    }

    static long numeric(String value) {
        try {
            return DecimalInput.id(value, "id");
        } catch (RuntimeException ex) {
            throw conflict("EVIDENCE_SPEC_ID_INVALID");
        }
    }

    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static BusinessException invalid() {
        return BusinessException.error(ErrorCode.VALIDATION_ERROR);
    }

    static BusinessException conflict(String reason) {
        return BusinessException.error(ErrorCode.CONFLICT).diagnosed(reason);
    }

    static BusinessException unavailable(String reason) {
        return BusinessException.error(ErrorCode.DEPENDENCY_UNAVAILABLE).diagnosed(reason);
    }
}

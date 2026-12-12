package com.streamfusion.platform.algorithm.task.controller;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.algorithm.result.ResultObjectKeys;
import com.streamfusion.platform.algorithm.result.ResultOutput;
import com.streamfusion.platform.algorithm.result.VideoEvidence;
import com.streamfusion.platform.algorithm.task.pojo.dto.ResultBatch;
import com.streamfusion.platform.algorithm.task.pojo.dto.ResultBatch.*;
import com.streamfusion.platform.algorithm.task.service.impl.NodeResultRevisions;
import com.streamfusion.platform.algorithm.task.service.impl.NodeVideoReceipts;
import com.streamfusion.platform.algorithm.task.service.impl.ResultImageAvailability;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.response.R;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import java.io.IOException;
import java.security.Principal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/algo/v2/events")
@RequiredArgsConstructor
public class NodeResultController {
    private static final long IMAGE_CHECK_BUDGET_NANOS = Duration.ofSeconds(2).toNanos();
    private final ObjectMapper json;
    private final Validator validator;
    private final NodeResultRevisions revisions;
    private final NodeVideoReceipts videos;
    private final ResultImageAvailability images;
    private final MeterRegistry metrics;

    @PostMapping("/video/authorize")
    public R<VideoEvidence.Ack> authorizeVideo(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @RequestBody JsonNode raw) {
        return R.success(videos.authorizeUpload(node.getName(), instance, parseVideo(raw)));
    }

    @PostMapping("/video")
    public R<VideoEvidence.Ack> video(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @RequestBody JsonNode raw) {
        return R.success(videos.accept(node.getName(), instance, parseVideo(raw)));
    }

    private VideoEvidence.Report parseVideo(JsonNode raw) {
        try {
            if (!raw.isObject()
                    || !raw.path("schemaVersion").isTextual()
                    || !raw.path("bindingId").isTextual()
                    || !raw.path("state").isTextual()
                    || raw.hasNonNull("errorCode") && !raw.path("errorCode").isTextual()
                    || raw.hasNonNull("sha256") && !raw.path("sha256").isTextual()
                    || !raw.path("preMs").isIntegralNumber()
                    || !raw.path("postMs").isIntegralNumber()
                    || raw.hasNonNull("sizeBytes") && !raw.path("sizeBytes").isIntegralNumber())
                throw invalid();
            VideoEvidence.Report report =
                    json.readerFor(VideoEvidence.Report.class)
                            .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                            .readValue(raw);
            if (!validator.validate(report).isEmpty()
                    || !report.eventId().toString().equalsIgnoreCase(raw.path("eventId").asText())
                    || !report.runId().toString().equalsIgnoreCase(raw.path("runId").asText())
                    || !report.evidenceId()
                            .toString()
                            .equalsIgnoreCase(raw.path("evidenceId").asText())) throw invalid();
            return report;
        } catch (IOException | IllegalArgumentException ex) {
            throw invalid();
        }
    }

    @PostMapping("/batch")
    public R<Replied> batch(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @Valid @RequestBody ResultBatch batch) {
        var responses = new ArrayList<Ack>(batch.items().size());
        long started = System.nanoTime();
        for (int i = 0; i < batch.items().size(); i++) {
            JsonNode raw = batch.items().get(i);
            long itemStarted = System.nanoTime();
            var ack = process(node.getName(), instance, i, raw, started);
            responses.add(ack);
            String revision =
                    switch (ack.revision()) {
                        case 1 -> "1";
                        case 2 -> "2";
                        case null, default -> "invalid";
                    };
            metrics.timer("algorithm.result.receipt", "revision", revision, "status", ack.status())
                    .record(System.nanoTime() - itemStarted, TimeUnit.NANOSECONDS);
        }
        return R.success(new Replied(responses));
    }

    private Ack process(String node, UUID instance, int index, JsonNode raw, long batchStarted) {
        String id =
                raw != null
                                && raw.path("eventId").isTextual()
                                && raw.path("eventId").asText().length() == 36
                        ? raw.path("eventId").asText()
                        : null;
        Integer rev =
                raw != null && raw.path("revision").isInt()
                        ? raw.path("revision").intValue()
                        : null;
        try {
            if (raw == null || !raw.isObject()) throw invalid();
            Class<? extends Item> type =
                    switch (raw.path("operation").asText()) {
                        case "OPEN" -> Open.class;
                        case "EVIDENCE_UPDATE" -> Update.class;
                        default -> throw invalid();
                    };
            Item item =
                    json.readerFor(type)
                            .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                            .readValue(raw);
            if (!validator.validate(item).isEmpty()) throw invalid();
            var image = item.evidence().annotated();
            if (item instanceof Open e) {
                if ((e.output() == null && "RECOGNITION".equals(e.resultKind()))
                        || (e.output() != null && !ResultOutput.valid(e.output()))
                        || e.boxes().size() != Math.min(16, e.totalBoxCount())
                        || e.boxes().stream()
                                .anyMatch(
                                        b ->
                                                b.xyxy().get(0) >= b.xyxy().get(2)
                                                        || b.xyxy().get(1) >= b.xyxy().get(3))
                        || !("PENDING".equals(image.state()) && image.evidenceId() != null
                                || "DISABLED".equals(image.state()) && image.evidenceId() == null)
                        || ("DISABLED".equals(image.state()) && image.objectKey() != null)
                        || ("PENDING".equals(image.state())
                                && image.objectKey() != null
                                && !ResultObjectKeys.isValidAnnotatedKey(
                                        image.objectKey(), image.evidenceId().toString()))
                        || image.errorCode() != null
                        || image.sizeBytes() != null
                        || image.sha256() != null) throw invalid();
            } else if (image.evidenceId() == null
                    || item.revision() == 3 && !"READY".equals(image.state())
                    || !("READY".equals(image.state())
                                    && image.sizeBytes() != null
                                    && image.sha256() != null
                                    && image.errorCode() == null
                                    && (image.objectKey() == null
                                            || ResultObjectKeys.isValidAnnotatedKey(
                                                    image.objectKey(),
                                                    image.evidenceId().toString()))
                            || "MISSING".equals(image.state())
                                    && image.sizeBytes() == null
                                    && image.sha256() == null
                                    && image.errorCode() != null
                                    && image.objectKey() == null)) throw invalid();
            // Keep a slow object store from holding a request for 32 consecutive timeouts.
            boolean deferImageCheck =
                    "READY".equals(image.state())
                            && System.nanoTime() - batchStarted >= IMAGE_CHECK_BUDGET_NANOS;
            var checked = deferImageCheck ? null : images.check(node, instance, item);
            var ack = revisions.accept(node, instance, index, item, checked);
            if (deferImageCheck && "IMAGE_NOT_READABLE".equals(ack.code()))
                return new Ack(index, id, rev, "RETRY", "IMAGE_CHECK_DEFERRED", null);
            return ack;
        } catch (IOException | IllegalArgumentException ex) {
            return new Ack(index, id, rev, "REJECTED", "INVALID_ITEM", null);
        } catch (BusinessException ex) {
            return new Ack(
                    index,
                    id,
                    rev,
                    ex.code() == ErrorCode.CONFLICT ? "CONFLICT" : "REJECTED",
                    ex.code().name(),
                    null);
        } catch (DuplicateKeyException | TransientDataAccessException ex) {
            return new Ack(index, id, rev, "RETRY", "DATABASE_BUSY", null);
        }
    }

    private static BusinessException invalid() {
        return BusinessException.error(ErrorCode.VALIDATION_ERROR);
    }
}

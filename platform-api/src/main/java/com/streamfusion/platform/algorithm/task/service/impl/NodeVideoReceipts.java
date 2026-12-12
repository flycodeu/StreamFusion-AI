package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.result.VideoEvidence;
import com.streamfusion.platform.algorithm.result.VideoEvidence.Ack;
import com.streamfusion.platform.algorithm.result.VideoEvidence.Report;
import com.streamfusion.platform.algorithm.task.mapper.ResultRevisionMapper;
import com.streamfusion.platform.algorithm.task.mapper.VideoReceiptMapper;
import com.streamfusion.platform.algorithm.task.mapper.VideoReceiptMapper.Origin;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.storage.objects.model.StorageObjectLocation;
import com.streamfusion.platform.storage.objects.service.StorageEvidenceWriter;
import com.streamfusion.platform.storage.s3.StorageRemoteException;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class NodeVideoReceipts {
    private final VideoReceiptMapper videos;
    private final ResultRevisionMapper revisions;
    private final TaskDocuments docs;
    private final ResultMediaLocations locations;
    private final StorageEvidenceWriter storage;
    private final Clock clock;

    public Ack authorizeUpload(String node, UUID instance, Report report) {
        if (report.missing()) return ack(report, "REJECTED", "NO_VIDEO");
        return process(node, instance, report, true);
    }

    public Ack accept(String node, UUID instance, Report report) {
        return process(node, instance, report, false);
    }

    private Ack process(String node, UUID instance, Report report, boolean preflight) {
        try {
            if (revisions.registered(node, instance.toString()) != 1)
                return ack(report, "REJECTED", "FORBIDDEN");
            var id = report.eventId().toString();
            var source = videos.origin(id);
            if (source == null) return ack(report, "RETRY", "EVENT_PENDING");
            if (!node.equals(source.sourceNodeId())
                    || !report.runId().toString().equals(source.runId())
                    || !report.bindingId().equals(source.bindingId())
                    || !"ALARM".equals(source.resultKind()))
                return ack(report, "REJECTED", "EVENT_MISMATCH");
            if (source.videoJson() != null) return replay(report, source.videoJson());
            if (!authorized(source, report)) return ack(report, "REJECTED", "VIDEO_NOT_AUTHORIZED");
            if (preflight) return ack(report, "AUTHORIZED", null);

            var receipt = verify(source, report);
            if (receipt == null) return ack(report, "RETRY", "VIDEO_NOT_READABLE");
            var end = source.observedAt().plusNanos(report.postMs() * 1_000_000L);
            if (videos.attach(
                            id,
                            node,
                            instance.toString(),
                            source.specSha256(),
                            end,
                            receipt.instanceId(),
                            receipt.bucket(),
                            docs.encode(receipt))
                    == 1) return ack(report, "ACCEPTED", null);
            var current = videos.origin(id);
            if (current != null && current.videoJson() == null && !authorized(current, report))
                return ack(report, "REJECTED", "VIDEO_NOT_AUTHORIZED");
            if (current == null || current.videoJson() == null)
                return ack(report, "RETRY", "AUTHORITY_CHANGED");
            return replay(report, current.videoJson());
        } catch (TransientDataAccessException ex) {
            return ack(report, "RETRY", "DATABASE_BUSY");
        }
    }

    private boolean authorized(Origin source, Report report) {
        if (!TaskDocuments.digest(source.specText()).equals(source.specSha256())) return false;
        var spec = docs.readSnapshot(source.specText());
        if (!"PLATFORM".equals(spec.path("sourceOrigin").asText())
                || !"2.2".equals(spec.path("schemaVersion").asText())) return false;
        var binding =
                spec.path("scenarios")
                        .valueStream()
                        .filter(b -> report.bindingId().equals(b.path("taskScenarioId").asText()))
                        .findFirst()
                        .orElse(null);
        if (binding == null || !binding.path("scenarioCode").asText().equals(source.scenarioCode()))
            return false;
        var policy = binding.path("evidence");
        if (!policy.path("recordingAuthorized").booleanValue()
                || !report.matches(
                        authorizedMillis(policy.path("preRecordSeconds")),
                        authorizedMillis(policy.path("postRecordSeconds")))) return false;

        var observed = PlatformTime.toInstant(source.observedAt());
        var from = observed.minusMillis(report.preMs());
        var until =
                report.postMs() == 0 ? observed.plusNanos(1) : observed.plusMillis(report.postMs());
        // The node may buffer authorized frames before its first business observation.
        var granted = source.acceptedAt() == null ? source.startedAt() : source.acceptedAt();
        if (source.startedAt() == null
                || source.leaseUntil() == null
                || source.observedAt().isBefore(source.startedAt())
                || from.isBefore(PlatformTime.toInstant(granted))
                || until.isAfter(PlatformTime.toInstant(source.leaseUntil()))
                || source.videoRevokedAt() != null
                        && until.isAfter(PlatformTime.toInstant(source.videoRevokedAt()))
                || source.stoppedAt() != null
                        && until.isAfter(PlatformTime.toInstant(source.stoppedAt()))
                || until.isAfter(clock.instant())) return false;
        var schedule = docs.json().convertValue(spec.get("schedule"), TaskConfigDto.Schedule.class);
        return ObservationCalendar.coversClip(
                schedule, Instant.parse(spec.path("scheduleAnchor").asText()), from, until);
    }

    private static int authorizedMillis(JsonNode seconds) {
        return seconds.isInt() && seconds.intValue() >= 0 && seconds.intValue() <= 300
                ? seconds.intValue() * 1000
                : -1;
    }

    private VideoEvidence verify(Origin source, Report report) {
        if (report.missing()) return new VideoEvidence(report, null, null, null, null);
        var target =
                source.storageInstanceId() == null
                        ? locations.nodes().get(source.sourceNodeId())
                        : new ResultMediaLocations.Location(
                                source.storageInstanceId(), source.bucket());
        if (target == null) return null;
        var location =
                new StorageObjectLocation(target.instanceId(), target.bucket(), report.key());
        try {
            var checked =
                    storage.verify(
                            location,
                            report.sizeBytes(),
                            VideoEvidence.CONTENT_TYPE,
                            null,
                            null,
                            report.sha256(),
                            VideoEvidence.MAX_BYTES);
            return checked == null || checked.etag().isBlank()
                    ? null
                    : new VideoEvidence(
                            report,
                            target.instanceId(),
                            target.bucket(),
                            checked.etag(),
                            checked.objectVersionId());
        } catch (StorageRemoteException | BusinessException ex) {
            return null;
        }
    }

    private Ack replay(Report report, String stored) {
        return docs.read(stored, VideoEvidence.class).report().equals(report)
                ? ack(report, "DUPLICATE", null)
                : ack(report, "REJECTED", "VIDEO_CONFLICT");
    }

    private static Ack ack(Report report, String status, String code) {
        return new Ack(report.eventId(), report.evidenceId(), status, code);
    }
}

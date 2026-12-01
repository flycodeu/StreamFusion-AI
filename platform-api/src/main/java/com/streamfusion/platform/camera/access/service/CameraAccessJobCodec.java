package com.streamfusion.platform.camera.access.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.camera.access.entity.CameraAccessJobEntity;
import com.streamfusion.platform.camera.access.mapper.CameraAccessJobMapper;
import com.streamfusion.platform.camera.access.service.CameraAccessJobsService.Payload;
import com.streamfusion.platform.camera.driver.profile.CameraStreamClassification;
import com.streamfusion.platform.camera.driver.spi.CameraAccessCatalog;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Encrypts/decrypts job secret envelopes and renders polymorphic job views (CATALOG, SCAN,
 * BULK_IMPORT).
 */
@Component
@RequiredArgsConstructor
class CameraAccessJobCodec {
    private final CameraAccessJobMapper jobs;
    private final CameraCryptoService crypto;
    private final ObjectMapper json;
    private final CameraStreamClassification classification;

    void clearSecret(CameraAccessJobEntity job) {
        jobs.update(
                null,
                new LambdaUpdateWrapper<CameraAccessJobEntity>()
                        .eq(CameraAccessJobEntity::getId, job.getId())
                        .set(CameraAccessJobEntity::getSecretCiphertext, null)
                        .set(CameraAccessJobEntity::getSecretNonce, null)
                        .set(CameraAccessJobEntity::getSecretTag, null)
                        .set(CameraAccessJobEntity::getEncryptionKeyId, null));
        job.setSecretCiphertext(null);
    }

    Payload payload(CameraAccessJobEntity job) {
        var node =
                crypto.decrypt(
                        aad(job),
                        new CameraCryptoService.Envelope(
                                job.getEncryptionKeyId(),
                                job.getSecretNonce(),
                                job.getSecretCiphertext(),
                                job.getSecretTag()));
        try {
            return json.treeToValue(node, Payload.class);
        } catch (Exception ex) {
            throw BusinessException.error(ErrorCode.DEPENDENCY_UNAVAILABLE);
        }
    }

    void encrypt(CameraAccessJobEntity job, Payload payload) {
        var envelope = crypto.encrypt(aad(job), payload, 1_048_576);
        job.setEncryptionKeyId(envelope.keyId());
        job.setSecretNonce(envelope.nonce());
        job.setSecretCiphertext(envelope.ciphertext());
        job.setSecretTag(envelope.tag());
    }

    Map<String, Object> result(CameraAccessJobEntity job) {
        try {
            return json.readValue(job.getResultSummary(), new TypeReference<>() {});
        } catch (Exception ex) {
            throw BusinessException.error(ErrorCode.INTERNAL_ERROR);
        }
    }

    Map<String, Object> view(
            CameraAccessJobEntity job, Payload payload, Set<String> reusableChannels) {
        CameraAccessCatalog catalog = payload == null ? null : payload.catalog();
        CameraNetworkScan.Result scanResult = payload == null ? null : payload.scanResult();
        var value = new LinkedHashMap<String, Object>();
        value.put("jobId", job.getId().toString());
        value.put("version", job.getVersion().toString());
        value.put("status", job.getStatus());
        value.put("method", job.getMethod());
        value.put("kind", job.getJobKind());
        value.put(
                "sourceVersion",
                job.getSourceVersion() == null ? null : job.getSourceVersion().toString());
        if ("BULK_IMPORT".equals(job.getJobKind())) {
            value.put("bulk", bulkProgress(job));
        }
        value.put("hosts", scanResult == null ? List.of() : scanResult.hosts());
        value.put("scannedTargets", scanResult == null ? 0 : scanResult.scannedTargets());
        value.put(
                "totalTargets",
                payload == null || payload.scan() == null ? 0 : payload.scan().hosts().size());
        value.put("page", catalog == null ? null : catalog.page());
        value.put("sourceId", job.getSourceId() == null ? null : job.getSourceId().toString());
        value.put("expiresAt", job.getExpiresAt().atZone(PlatformTime.ZONE).toInstant());
        value.put(
                "complete",
                "BULK_IMPORT".equals(job.getJobKind())
                        ? "SUCCEEDED".equals(job.getStatus())
                        : scanResult != null
                                ? scanResult.complete()
                                : catalog != null && catalog.complete());
        value.put("device", deviceView(catalog));
        value.put("candidates", candidateViews(catalog, reusableChannels));
        value.put(
                "warnings",
                scanResult != null && !scanResult.complete()
                        ? List.of("SCAN_TIME_LIMIT_REACHED")
                        : catalog == null ? List.of() : catalog.warnings());
        value.put(
                "diagnostic",
                job.getReasonCode() == null
                        ? null
                        : Map.of(
                                "reasonCode",
                                job.getReasonCode(),
                                "actionHint",
                                CameraAccessDiagnostics.actionHint(job.getReasonCode()),
                                "originTraceId",
                                safe(job.getOriginTraceId()),
                                "occurredAt",
                                job.getUpdatedAt().atZone(PlatformTime.ZONE).toInstant()));
        value.put("result", job.getResultSummary() == null ? null : result(job));
        return value;
    }

    private static Map<String, Object> bulkProgress(CameraAccessJobEntity job) {
        var progress = new LinkedHashMap<String, Object>();
        progress.put(
                "groupId", job.getBulkGroupId() == null ? null : job.getBulkGroupId().toString());
        progress.put(
                "pageNumber",
                Set.of("SUCCEEDED", "PARTIAL").contains(job.getStatus())
                        ? Math.max(1, job.getBulkNextPage() - 1)
                        : job.getBulkNextPage());
        progress.put("total", job.getBulkTotal());
        progress.put("processedCount", job.getBulkProcessedCount());
        progress.put("createdCount", job.getBulkCreatedCount());
        progress.put("existingCount", job.getBulkExistingCount());
        progress.put("failedCount", job.getBulkFailedCount());
        progress.put("duplicateCount", job.getBulkDuplicateCount());
        progress.put("maxItems", CameraBulkImportService.MAX_ITEMS);
        return progress;
    }

    private static Map<String, Object> deviceView(CameraAccessCatalog catalog) {
        if (catalog == null || catalog.device() == null) return null;
        return Map.of(
                "name",
                safe(catalog.device().name()),
                "manufacturer",
                safe(catalog.device().manufacturer()),
                "model",
                safe(catalog.device().model()),
                "firmware",
                safe(catalog.device().firmware()),
                "serialNumber",
                safe(catalog.device().serialNumber()));
    }

    private List<Map<String, Object>> candidateViews(
            CameraAccessCatalog catalog, Set<String> reusableChannels) {
        var candidates = new ArrayList<Map<String, Object>>();
        if (catalog == null) return candidates;
        for (int i = 0; i < catalog.channels().size(); i++) {
            var channel = catalog.channels().get(i);
            var profiles = new ArrayList<Map<String, Object>>();
            for (int p = 0; p < channel.profiles().size(); p++) {
                var profile = channel.profiles().get(p);
                var v = new LinkedHashMap<String, Object>();
                v.put("profileId", "p" + p);
                v.put("name", safe(profile.name()));
                v.put("usageHint", profile.usageHint());
                v.put(
                        "classification",
                        classification.classify(
                                profile.usageHint(),
                                "UNKNOWN".equals(profile.usageHint())
                                        ? "UNKNOWN"
                                        : "DEVICE_REPORTED",
                                profile.name()));
                v.put("videoCodec", profile.codec());
                v.put("width", profile.width());
                v.put("height", profile.height());
                v.put("frameRate", profile.frameRate());
                v.put("bitrateKbps", profile.bitrateKbps());
                profiles.add(v);
            }
            candidates.add(
                    Map.of(
                            "candidateId",
                            "c" + i,
                            "name",
                            safe(channel.name()),
                            "mappingRequired",
                            catalog.needsDeviceBinding(channel)
                                    && !reusableChannels.contains(channel.externalKey()),
                            "profiles",
                            profiles));
        }
        return candidates;
    }

    private static String aad(CameraAccessJobEntity job) {
        return "camera_access_job/" + job.getId() + "/" + job.getActorUserId();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}

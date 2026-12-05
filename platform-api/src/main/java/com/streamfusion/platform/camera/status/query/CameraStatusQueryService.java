package com.streamfusion.platform.camera.status.query;

import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.CameraSourceQueries;
import com.streamfusion.platform.camera.status.CameraStatusLayer;
import com.streamfusion.platform.camera.status.execution.CameraStatusCheckEntity;
import com.streamfusion.platform.camera.status.execution.CameraStatusCheckMapper;
import com.streamfusion.platform.camera.status.execution.CameraStatusSnapshotEntity;
import com.streamfusion.platform.camera.status.execution.CameraStatusSnapshotMapper;
import com.streamfusion.platform.camera.status.probe.CameraRtspTargetService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 相机状态只读查询服务，基于快照、配置版本与授权范围聚合分层巡检状态。 */
@Service
@RequiredArgsConstructor
public class CameraStatusQueryService {
    private static final int MAX_PAGE_PROFILES = 3200;
    private final CameraStatusCheckMapper checks;
    private final CameraStatusSnapshotMapper snapshots;
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraAccessService cameras;
    private final CameraCryptoService crypto;
    private final CameraRtspTargetService targets;
    private final CameraSourceQueries sources;
    private final Clock clock;

    @Transactional(readOnly = true)
    public CameraStatusSnapshotVo status(String cameraId) {
        long id = DecimalInput.id(cameraId, "cameraId");
        var actor = cameras.readActor();
        cameras.requireVisible(id, actor);
        var camera = channels.selectById(id);
        if (camera == null) throw error(ErrorCode.NOT_FOUND);
        var result =
                profileStatuses(List.of(camera), false).getOrDefault(id, List.of()).stream()
                        .map(
                                profile ->
                                        new CameraStatusSnapshotVo.Profile(
                                                profile.streamProfileId(),
                                                profile.control(),
                                                profile.media(),
                                                profile.upstream()))
                        .toList();
        return new CameraStatusSnapshotVo(Long.toString(id), nowInstant(), result);
    }

    @Transactional(readOnly = true)
    public CameraStatusCheckVo check(String cameraId, String checkId) {
        long id = DecimalInput.id(cameraId, "cameraId");
        cameras.requireVisible(id, cameras.readActor());
        var check = checks.selectById(DecimalInput.id(checkId, "checkId"));
        if (check == null || check.getCameraId() != id) throw error(ErrorCode.NOT_FOUND);
        return CameraStatusCheckVo.from(check);
    }

    public long countFailedDevices(CameraAccessService.Visibility visibility) {
        return channels.countFailedDevices(visibility, targets.upstreamKinds());
    }

    @Transactional(readOnly = true)
    public CameraStatusPageVo devicePage(CameraStatusPageQuery query) {
        if (query == null || query.getLayer() == null) throw error(ErrorCode.VALIDATION_ERROR);
        var actor = cameras.readActor();
        String name = query.getName() == null ? null : query.getName().strip();
        if (name != null) {
            if (name.codePointCount(0, name.length()) > 128
                    || name.codePoints().anyMatch(Character::isISOControl))
                throw error(ErrorCode.VALIDATION_ERROR);
            name = name.isEmpty() ? null : SqlPatterns.escapeLike(name);
        }
        String observation = query.getObservation();
        if (observation != null
                && !Set.of("NEVER", "ACCESSIBLE", "FAILED", "UNSUPPORTED").contains(observation))
            throw error(ErrorCode.VALIDATION_ERROR);
        var page =
                channels.pageDeviceStatus(
                        query.toPage(),
                        name,
                        observation,
                        query.getLayer().name(),
                        observation == null ? List.of() : targets.upstreamKinds(),
                        cameras.visibility(actor));
        var rows = page.getRecords();
        var addresses =
                sources.displayAddresses(
                        rows.stream().map(CameraChannelEntity::getSourceId).toList());
        var profilesByCamera = profileStatuses(rows, false);
        var items = new ArrayList<CameraStatusPageVo.Item>();
        for (var row : rows)
            items.add(
                    new CameraStatusPageVo.Item(
                            row.getId().toString(),
                            row.getDeviceId().toString(),
                            row.getName(),
                            row.getDeviceName(),
                            addresses.get(row.getSourceId()),
                            row.getLifecycle(),
                            row.getDefaultPreviewProfileId() == null
                                    ? null
                                    : row.getDefaultPreviewProfileId().toString(),
                            profilesByCamera.getOrDefault(row.getId(), List.of())));
        return new CameraStatusPageVo(
                items,
                page.getTotal(),
                query.getPage(),
                query.getSize(),
                nowInstant(),
                summary(items, query.getLayer()));
    }

    private static CameraStatusPageVo.Summary summary(
            List<CameraStatusPageVo.Item> items, CameraStatusLayer layer) {
        int accessible = 0, failed = 0, checking = 0, stale = 0, unknown = 0, disabled = 0;
        for (var item : items) {
            if (!"ENABLED".equals(item.lifecycle())) {
                disabled++;
                continue;
            }
            var representative = representativeProfile(item);
            var profile = selectSummaryLayer(representative, layer);
            if (profile == null) unknown++;
            else if (profile.latestCheck() != null
                    && Set.of("QUEUED", "RUNNING").contains(profile.latestCheck().executionState()))
                checking++;
            else if ("STALE".equals(profile.freshness())
                    || (profile.observation() != null && !profile.configurationCurrent())) stale++;
            else if ("CURRENT".equals(profile.freshness()) && profile.observation() != null) {
                if ("ACCESSIBLE".equals(profile.observation().value())) accessible++;
                else if ("FAILED".equals(profile.observation().value())) failed++;
                else unknown++;
            } else unknown++;
        }
        return new CameraStatusPageVo.Summary(
                items.size(), accessible, failed, checking, stale, unknown, disabled);
    }

    private static CameraStatusPageVo.Profile representativeProfile(CameraStatusPageVo.Item item) {
        // Mapper ordering is shared by status filtering, summaries and patrol creation.
        return item.profiles().stream()
                .filter(CameraStatusPageVo.Profile::enabled)
                .findFirst()
                .orElse(null);
    }

    public Map<Long, CameraDeviceStatusVo> deviceSummaries(
            List<com.streamfusion.platform.camera.device.mapper.CameraDeviceGroupRow> groups,
            CameraAccessService.Visibility visibility) {
        if (groups.isEmpty()) return Map.of();
        var rows =
                channels.statusRepresentatives(
                        groups.stream().map(row -> row.getDeviceId()).distinct().toList(),
                        null,
                        visibility,
                        3201);
        if (rows.size() > 3200) throw error(ErrorCode.CONFLICT);
        var facts = profileStatuses(rows, true);
        var grouped = new HashMap<Long, CameraStatusLayerVo>();
        for (var row : rows) {
            if (!"ENABLED".equals(row.getLifecycle())) continue;
            var candidates = facts.getOrDefault(row.getId(), List.of());
            var profile = candidates.isEmpty() ? null : candidates.getFirst();
            grouped.put(
                    row.getDeviceId(),
                    profile == null
                            ? null
                            : !"STATUS_LAYER_NOT_APPLICABLE"
                                            .equals(profile.upstream().blockingReasonCode())
                                    ? profile.upstream()
                                    : profile.control());
        }
        var result = new HashMap<Long, CameraDeviceStatusVo>();
        for (var group : groups) {
            int reachable = 0, failed = 0, unknown = 0;
            boolean stale = false, checking = false;
            Instant checked = null;
            var profile = grouped.get(group.getDeviceId());
            if (profile == null) {
                unknown = grouped.containsKey(group.getDeviceId()) ? 1 : 0;
            } else {
                checking =
                        profile.latestCheck() != null
                                && Set.of("QUEUED", "RUNNING")
                                        .contains(profile.latestCheck().executionState());
                if (profile.observation() != null) {
                    checked = profile.observation().observedAt();
                }
                if (!"CURRENT".equals(profile.freshness()) || !profile.configurationCurrent()) {
                    stale = "STALE".equals(profile.freshness());
                    unknown = 1;
                } else {
                    if ("ACCESSIBLE".equals(profile.observation().value())) reachable = 1;
                    else if ("FAILED".equals(profile.observation().value())) failed = 1;
                    else unknown = 1;
                }
            }
            String state = deriveDeviceGroupState(checking, failed, reachable, stale);
            result.put(
                    group.getDeviceId(),
                    new CameraDeviceStatusVo(state, checked, reachable, failed, unknown));
        }
        return result;
    }

    private static CameraStatusLayerVo selectSummaryLayer(
            CameraStatusPageVo.Profile representative, CameraStatusLayer requested) {
        if (representative == null) return null;
        if (!"STATUS_LAYER_NOT_APPLICABLE".equals(representative.upstream().blockingReasonCode())) {
            return representative.upstream();
        }
        return switch (requested) {
            case UPSTREAM -> representative.upstream();
            case CONTROL -> representative.control();
            case MEDIA -> representative.media();
        };
    }

    private static String deriveDeviceGroupState(
            boolean checking, int failed, int reachable, boolean stale) {
        if (checking) return "CHECKING";
        if (failed > 0) return "FAILED";
        if (reachable > 0) return "ACCESSIBLE";
        return stale ? "STALE" : "NEVER";
    }

    private static CameraStatusLayer resolveEffectiveLayer(
            long profileId,
            CameraStatusLayer layer,
            Set<Long> streamProfiles,
            Set<Long> platformProfiles) {
        if (streamProfiles.contains(profileId)) return CameraStatusLayer.MEDIA;
        if (platformProfiles.contains(profileId)) return CameraStatusLayer.UPSTREAM;
        return layer == CameraStatusLayer.UPSTREAM ? CameraStatusLayer.CONTROL : layer;
    }

    private Map<Long, List<CameraStatusPageVo.Profile>> profileStatuses(
            List<? extends CameraChannelEntity> rows, boolean representatives) {
        var cameraIds = rows.stream().map(CameraChannelEntity::getId).toList();
        var profileRows =
                cameraIds.isEmpty()
                        ? List.<CameraProfileEntity>of()
                        : representatives
                                ? profiles.statusRepresentatives(cameraIds)
                                : profiles.statusProfiles(cameraIds, MAX_PAGE_PROFILES + 1);
        if (profileRows.size() > MAX_PAGE_PROFILES) throw error(ErrorCode.CONFLICT);
        var profileCounts = new HashMap<Long, Integer>();
        for (var profile : profileRows)
            profileCounts.merge(profile.getChannelId(), 1, Integer::sum);
        if (profileCounts.values().stream().anyMatch(count -> count > 1000))
            throw error(ErrorCode.CONFLICT);
        var profileIds = profileRows.stream().map(CameraProfileEntity::getId).toList();
        var facts =
                profileIds.isEmpty()
                        ? List.<CameraStatusSnapshotEntity>of()
                        : snapshots.forProfiles(profileIds);
        var latestRows =
                profileIds.isEmpty()
                        ? List.<CameraStatusCheckEntity>of()
                        : checks.latestForProfiles(profileIds);
        var factByProfile = new HashMap<LayerKey, CameraStatusSnapshotEntity>();
        for (var fact : facts)
            factByProfile.put(new LayerKey(fact.getProfileId(), fact.getLayer()), fact);
        var latestByProfile = new HashMap<LayerKey, CameraStatusCheckEntity>();
        for (var latestCheck : latestRows)
            latestByProfile.put(
                    new LayerKey(latestCheck.getProfileId(), latestCheck.getLayer()), latestCheck);
        String activeKey = null;
        try {
            activeKey = crypto.activeKeyId();
        } catch (BusinessException ex) {
            /* Existing facts still use their own retained key below. */
        }
        var layers = new HashMap<LayerKey, CameraStatusLayerVo>();
        var prepared = targets.prepareBatch(rows, profileRows);
        var platformProfiles = prepared.platformProfiles();
        var streamProfiles = prepared.streamProfiles();
        for (var layer : CameraStatusLayer.values()) {
            var observedKeys = new HashMap<Long, String>();
            for (var fact : facts)
                if (layer.name().equals(fact.getLayer()))
                    observedKeys.put(fact.getProfileId(), fact.getConnectionKeyId());
            var applicableProfiles =
                    profileRows.stream()
                            .filter(
                                    profile ->
                                            (layer == CameraStatusLayer.UPSTREAM)
                                                    == platformProfiles.contains(profile.getId()))
                            .toList();
            var inspections = prepared.inspect(applicableProfiles, activeKey, observedKeys);
            for (var profile : profileRows) {
                var key = new LayerKey(profile.getId(), layer.name());
                layers.put(
                        key,
                        layerStatus(
                                layer,
                                factByProfile.get(key),
                                latestByProfile.get(key),
                                inspections.current().get(profile.getId()),
                                inspections.observed().get(profile.getId()),
                                resolveEffectiveLayer(
                                        profile.getId(), layer, streamProfiles, platformProfiles)));
            }
        }
        var profilesByCamera = new HashMap<Long, List<CameraStatusPageVo.Profile>>();
        for (var profile : profileRows) {
            var item =
                    new CameraStatusPageVo.Profile(
                            profile.getId().toString(),
                            profile.getLabel(),
                            profile.getUsageHint(),
                            Boolean.TRUE.equals(profile.getEnabled()),
                            layers.get(
                                    new LayerKey(
                                            profile.getId(), CameraStatusLayer.CONTROL.name())),
                            layers.get(
                                    new LayerKey(profile.getId(), CameraStatusLayer.MEDIA.name())),
                            layers.get(
                                    new LayerKey(
                                            profile.getId(), CameraStatusLayer.UPSTREAM.name())));
            profilesByCamera
                    .computeIfAbsent(profile.getChannelId(), ignored -> new ArrayList<>())
                    .add(item);
        }
        return profilesByCamera;
    }

    private static CameraStatusLayerVo layerStatus(
            CameraStatusLayer layer,
            CameraStatusSnapshotEntity fact,
            CameraStatusCheckEntity latest,
            CameraRtspTargetService.Inspection currentInspection,
            CameraRtspTargetService.Inspection observedInspection,
            CameraStatusLayer effectiveLayer) {
        boolean current =
                fact != null
                        && observedInspection != null
                        && observedInspection.connectionDigest() != null
                        && MessageDigest.isEqual(
                                fact.getConnectionDigest(), observedInspection.connectionDigest());
        String freshness = fact == null ? "NEVER" : current ? "CURRENT" : "STALE";
        String blocking =
                currentInspection == null
                        ? "CONFIGURATION_UNAVAILABLE"
                        : currentInspection.blockingReasonCode();
        if (effectiveLayer != layer
                || layer == CameraStatusLayer.UPSTREAM
                        && effectiveLayer != CameraStatusLayer.UPSTREAM)
            blocking = "STATUS_LAYER_NOT_APPLICABLE";
        return new CameraStatusLayerVo(
                layer,
                layer.probeKind(),
                fact == null ? null : CameraStatusObservationVo.from(fact),
                freshness,
                current,
                latest == null ? null : CameraStatusCheckVo.from(latest),
                blocking == null,
                blocking,
                current ? CameraStatusTimelineVo.from(fact) : null);
    }

    private record LayerKey(long profileId, String layer) {}

    private Instant nowInstant() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private static Instant instant(LocalDateTime value) {
        return PlatformTime.toInstant(value);
    }

    private static BusinessException error(ErrorCode code) {
        return BusinessException.error(code);
    }
}

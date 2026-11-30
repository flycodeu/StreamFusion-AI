package com.streamfusion.platform.camera.service;

import static com.streamfusion.platform.camera.service.CameraAssetRules.invalid;
import static com.streamfusion.platform.camera.service.CameraAssetRules.requireWrite;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.camera.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.mapper.CameraScopeMapper;
import com.streamfusion.platform.camera.pojo.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraDeviceEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraSourceEntity;
import com.streamfusion.platform.camera.pojo.vo.CameraDeviceDeleteVo;
import com.streamfusion.platform.camera.service.CameraAccessService.Actor;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.CameraReferenceDetails;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.monitor.audit.pojo.dto.AuditContextDto;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CameraAssetRemovalService {
    private final CameraChannelMapper channels;
    private final CameraDeviceMapper devices;
    private final CameraProfileMapper profiles;
    private final CameraScopeMapper scopes;
    private final CameraAccessService access;
    private final CameraAssetRelations relations;
    private final CameraLocatorService locators;
    private final CameraSourceService sources;
    private final CameraSourceQueries sourceQueries;
    private final CameraAssetAudit assetAudit;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CameraDeviceDeleteVo previewDeviceDelete(String deviceId) {
        access.requireSuper(access.readActor());
        var snapshot = snapshot(deviceId, false);
        return new CameraDeviceDeleteVo(
                deviceId,
                snapshot.channels().size(),
                snapshot.removesSource(),
                snapshot.revision());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean deleteDeviceAsset(String deviceId, String header, AuditContextDto context) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        if (header == null) throw BusinessException.error(ErrorCode.PRECONDITION_REQUIRED);
        if (!header.matches("\"[rk]-[a-f0-9]{64}\"")) throw invalid("revision");

        var snapshot = snapshot(deviceId, true);
        boolean removeSource = header.charAt(1) == 'r';
        if (!header.substring(3, header.length() - 1).equals(snapshot.fingerprint())
                || (removeSource && !snapshot.removesSource()))
            throw BusinessException.error(ErrorCode.PRECONDITION_FAILED);
        for (var camera : snapshot.channels()) {
            clearDefault(camera);
        }
        for (var profile : snapshot.profiles()) {
            locators.delete(profile.getId());
            requireWrite(profiles.deleteById(profile.getId()));
        }
        for (var camera : snapshot.channels()) {
            requireWrite(channels.deleteById(camera.getId()));
            assetAudit.channelDeleted(actor, camera, context);
        }
        var device = snapshot.device();
        requireWrite(devices.deleteById(device.getId()));
        assetAudit.deviceDeleted(actor, device, context);
        if (removeSource) {
            sources.deleteSource(snapshot.source(), actor, context);
        }
        return removeSource;
    }

    void deleteChannel(CameraChannelEntity camera, Actor actor, AuditContextDto context) {
        long id = camera.getId();
        if (camera.getDeviceId() != null
                && channels.selectCount(
                                new LambdaQueryWrapper<CameraChannelEntity>()
                                        .eq(CameraChannelEntity::getDeviceId, camera.getDeviceId()))
                        == 1) {
            long deviceGrants = scopes.deviceGrantCount(camera.getDeviceId());
            if (deviceGrants > 0) throw referenced("DIRECT_DEVICE_GRANT", deviceGrants);
        }
        clearDefault(camera);
        for (var profile : relations.profiles(id)) {
            locators.delete(profile.getId());
            requireWrite(profiles.deleteById(profile.getId()));
        }
        requireWrite(channels.deleteById(id));
        assetAudit.channelDeleted(actor, camera, context);
    }

    private Snapshot snapshot(String deviceId, boolean lock) {
        long key = DecimalInput.id(deviceId, "deviceId");
        var device = relations.device(key, lock);
        var query =
                new LambdaQueryWrapper<CameraChannelEntity>()
                        .eq(CameraChannelEntity::getDeviceId, key);
        var rows =
                channels.selectList(
                        query.orderByAsc(CameraChannelEntity::getId)
                                .last(lock ? "LIMIT 10001 FOR UPDATE" : "LIMIT 10001"));
        CameraGroupRules.bounded(rows.size());
        if (rows.isEmpty()) throw BusinessException.error(ErrorCode.NOT_FOUND);
        long grants = scopes.deviceGrantCount(device.getId());
        if (grants > 0) throw referenced("DIRECT_DEVICE_GRANT", grants);
        long sourceId = rows.getFirst().getSourceId();
        var source =
                lock ? sources.lockForAssetDelete(sourceId) : sourceQueries.requireSource(sourceId);
        // A platform connection is a reusable directory configuration even when it has no
        // remaining imported assets.
        boolean exclusive =
                !"PLATFORM".equals(source.getConnectionCategory())
                        && rows.stream().allMatch(row -> row.getSourceId() == sourceId)
                        && sources.isExclusiveToAsset(sourceId, rows.size(), true);
        List<Long> ids = rows.stream().map(CameraChannelEntity::getId).toList();
        List<CameraProfileEntity> members = new ArrayList<>();
        for (int offset = 0; offset < ids.size(); offset += 500) {
            members.addAll(
                    profiles.selectList(
                            new LambdaQueryWrapper<CameraProfileEntity>()
                                    .in(
                                            CameraProfileEntity::getChannelId,
                                            ids.subList(offset, Math.min(offset + 500, ids.size())))
                                    .orderByAsc(CameraProfileEntity::getId)));
        }
        var digest = digest();
        hash(digest, deviceId + ":" + device.getVersion());
        hash(digest, source.getId() + ":" + source.getVersion());
        rows.forEach(row -> hash(digest, "c:" + row.getId() + ":" + row.getVersion()));
        members.forEach(row -> hash(digest, "p:" + row.getId() + ":" + row.getVersion()));
        return new Snapshot(
                device,
                rows,
                members,
                source,
                exclusive,
                HexFormat.of().formatHex(digest.digest()));
    }

    private void clearDefault(CameraChannelEntity camera) {
        if (camera.getDefaultPreviewProfileId() != null)
            requireWrite(
                    channels.update(
                            null,
                            new LambdaUpdateWrapper<CameraChannelEntity>()
                                    .eq(CameraChannelEntity::getId, camera.getId())
                                    .set(CameraChannelEntity::getDefaultPreviewProfileId, null)));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static void hash(MessageDigest digest, String field) {
        digest.update(field.getBytes(StandardCharsets.US_ASCII));
        digest.update((byte) '\n');
    }

    private static BusinessException referenced(String type, long count) {
        return BusinessException.error(
                ErrorCode.CAMERA_REFERENCED,
                new CameraReferenceDetails(
                        List.of(new CameraReferenceDetails.Reference(type, count))));
    }

    private record Snapshot(
            CameraDeviceEntity device,
            List<CameraChannelEntity> channels,
            List<CameraProfileEntity> profiles,
            CameraSourceEntity source,
            boolean removesSource,
            String fingerprint) {
        String revision() {
            return (removesSource ? "r-" : "k-") + fingerprint;
        }
    }
}

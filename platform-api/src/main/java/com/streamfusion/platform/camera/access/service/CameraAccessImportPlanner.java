package com.streamfusion.platform.camera.access.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.camera.access.model.CameraConnection;
import com.streamfusion.platform.camera.access.model.ImportSelection;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceGroupMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.driver.profile.CameraStreamClassification;
import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.driver.spi.CameraAccessCatalog;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.CameraSourceRules;
import com.streamfusion.platform.camera.source.CameraSourceService;
import com.streamfusion.platform.camera.source.mapper.CameraSourceBindingMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Validates candidate/profile selections, verifies existing channel/device bindings, and signs
 * placement confirmation proofs before any asset write occurs.
 */
@Component
@RequiredArgsConstructor
class CameraAccessImportPlanner {
    private final CameraSourceService sources;
    private final CameraAccessAdapterRegistry adapters;
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraDeviceMapper devices;
    private final CameraDeviceGroupMapper memberships;
    private final CameraSourceBindingMapper bindings;
    private final CameraAccessService access;
    private final CameraCryptoService crypto;
    private final CameraStreamClassification classification;

    record Selected(
            int index,
            CameraAccessCatalog.Channel channel,
            List<Integer> profileIndexes,
            Integer defaultIndex) {}

    record Prepared(
            List<Selected> selected,
            Long groupId,
            Map<String, CameraChannelEntity> existing,
            Map<Long, List<CameraProfileEntity>> profiles,
            String proof,
            int deviceCount,
            int newDeviceCount,
            int unresolvedCount,
            Long targetDeviceId) {}

    ImportSelection bulkSelection(CameraAccessCatalog catalog, Long groupId) {
        if (catalog.channels().size() != 1
                || !adapters.supportsCategory(catalog.adapterType(), "PLATFORM")) throw invalid();
        var found = catalog.channels().getFirst().profiles();
        List<String> profileIds = IntStream.range(0, found.size()).mapToObj(i -> "p" + i).toList();
        String defaultProfile = null;
        for (int i = 0; i < found.size(); i++) {
            var profile = found.get(i);
            if ("MAIN"
                    .equals(
                            classification
                                    .classify(profile.usageHint(), "UNKNOWN", profile.name())
                                    .usageHint())) {
                defaultProfile = "p" + i;
                break;
            }
        }
        if (defaultProfile == null && found.size() == 1) defaultProfile = "p0";
        return new ImportSelection(
                List.of(new ImportSelection.Selection("c0", profileIds, defaultProfile)),
                groupId == null ? null : groupId.toString(),
                null);
    }

    Prepared prepare(
            CameraConnection connection,
            CameraAccessCatalog catalog,
            ImportSelection input,
            Actor actor) {
        access.requireSuper(actor);
        if (connection == null
                || catalog == null
                || input == null
                || input.selections() == null
                || input.selections().isEmpty()
                || input.selections().size() > 256
                || !adapters.methods().contains(catalog.adapterType())
                || "AUTO".equals(catalog.adapterType())) throw invalid();
        if (connection.sourceId() != null) {
            var resolved = sources.resolveConnection(connection);
            if (!"AUTO".equals(resolved.method())
                    && !catalog.adapterType().equals(resolved.method())) throw invalid();
        } else if (!"AUTO".equals(connection.method())
                && !catalog.adapterType().equals(connection.method())) throw invalid();
        if (input.target() != null && input.groupId() != null) throw invalid();
        Long group = input.groupId() == null ? null : DecimalInput.id(input.groupId(), "groupId");
        List<Selected> selected = parseSelections(catalog, input);
        Map<String, CameraChannelEntity> existing = new TreeMap<>();
        Map<Long, List<CameraProfileEntity>> existingProfiles = new TreeMap<>();
        Long sourceId =
                connection.sourceId() == null
                        ? null
                        : DecimalInput.id(connection.sourceId(), "sourceId");
        if (sourceId != null)
            existing.putAll(
                    existingChannels(
                            sourceId,
                            selected.stream().map(item -> item.channel().externalKey()).toList()));
        Long targetDeviceId = bindExplicitTarget(sourceId, input.target(), selected, existing);
        loadExistingProfiles(sourceId, existing, existingProfiles);
        int unresolved = 0;
        Map<String, Long> sourceDevices = new TreeMap<>();
        Set<Long> localDevices = new HashSet<>();
        Set<String> newDevices = new HashSet<>();
        for (var item : selected) {
            var observed = catalog.deviceForImport(item.channel());
            var previous = existing.get(item.channel().externalKey());
            Long owner =
                    targetDeviceId != null || previous == null
                            ? targetDeviceId
                            : previous.getDeviceId();
            Long mapped = null;
            if (observed != null) {
                String key = opaque(observed.externalKey(), 512);
                if (sourceId != null) {
                    if (!sourceDevices.containsKey(key))
                        sourceDevices.put(key, bindings.deviceId(sourceId, key));
                    mapped = sourceDevices.get(key);
                    if (owner != null
                            && (mapped != null && !mapped.equals(owner)
                                    || mapped == null && targetDeviceId == null))
                        throw BusinessException.error(ErrorCode.CONFLICT);
                }
            }
            if (owner == null && catalog.needsDeviceBinding(item.channel())) {
                unresolved++;
            } else if (owner != null) {
                localDevices.add(owner);
            } else if (mapped != null) {
                localDevices.add(mapped);
            } else if (observed != null) {
                newDevices.add(observed.externalKey());
            }
        }
        String proof =
                signProof(
                        connection,
                        catalog,
                        input,
                        selected,
                        existing,
                        existingProfiles,
                        sourceDevices);
        return new Prepared(
                selected,
                group,
                existing,
                existingProfiles,
                proof,
                localDevices.size() + newDevices.size(),
                newDevices.size(),
                unresolved,
                targetDeviceId);
    }

    private List<Selected> parseSelections(CameraAccessCatalog catalog, ImportSelection input) {
        List<Selected> selected = new ArrayList<>();
        Set<Integer> candidates = new HashSet<>();
        Set<String> externalChannels = new HashSet<>();
        for (var command : input.selections()) {
            if (command == null || command.profileIds() == null || command.profileIds().size() > 8)
                throw invalid();
            int index = localIndex(command.candidateId(), 'c', catalog.channels().size());
            if (!candidates.add(index)) throw invalid();
            var channel = catalog.channels().get(index);
            opaque(channel.externalKey(), 512);
            if (!externalChannels.add(channel.externalKey())) throw invalid();
            Set<Integer> selectedProfiles = new TreeSet<>();
            Set<String> externalProfiles = new HashSet<>();
            for (String profileId : command.profileIds()) {
                int pi = localIndex(profileId, 'p', channel.profiles().size());
                if (!selectedProfiles.add(pi)) throw invalid();
                var profile = channel.profiles().get(pi);
                opaque(profile.externalKey(), 512);
                if (!externalProfiles.add(profile.externalKey())
                        || profile.locator() == null
                        || !catalog.adapterType().equals(profile.locator().kind())) throw invalid();
            }
            Integer defaultIndex =
                    command.defaultProfileId() == null
                            ? null
                            : localIndex(
                                    command.defaultProfileId(), 'p', channel.profiles().size());
            if (defaultIndex != null && !selectedProfiles.contains(defaultIndex)) throw invalid();
            selected.add(new Selected(index, channel, List.copyOf(selectedProfiles), defaultIndex));
        }
        selected.sort(Comparator.comparingInt(Selected::index));
        return selected;
    }

    Set<String> reusableChannelKeys(long sourceId, CameraAccessCatalog catalog) {
        var candidates = catalog.channels().stream().filter(catalog::needsDeviceBinding).toList();
        var existing =
                existingChannels(
                        sourceId,
                        candidates.stream().map(CameraAccessCatalog.Channel::externalKey).toList());
        Set<String> reusable = new HashSet<>();
        Map<String, Long> observedOwners = new TreeMap<>();
        for (var channel : candidates) {
            var previous = existing.get(channel.externalKey());
            if (previous == null) continue;
            var observed = catalog.deviceFor(channel);
            if (observed == null) {
                reusable.add(channel.externalKey());
                continue;
            }
            String key = opaque(observed.externalKey(), 512);
            if (!observedOwners.containsKey(key))
                observedOwners.put(key, bindings.deviceId(sourceId, key));
            if (previous.getDeviceId().equals(observedOwners.get(key)))
                reusable.add(channel.externalKey());
        }
        return reusable;
    }

    private Map<String, CameraChannelEntity> existingChannels(
            long sourceId, List<String> externalChannels) {
        if (externalChannels.isEmpty()) return Map.of();
        var mappings = bindings.importedChannels(sourceId, externalChannels);
        if (mappings.isEmpty()) return Map.of();
        var channelIds =
                mappings.stream().map(CameraSourceBindingMapper.ChannelBinding::channelId).toList();
        var rows =
                channels.selectByIds(channelIds).stream()
                        .collect(
                                java.util.stream.Collectors.toMap(
                                        CameraChannelEntity::getId,
                                        java.util.function.Function.identity()));
        Map<String, CameraChannelEntity> existing = new TreeMap<>();
        for (var mapping : mappings) {
            var channel = rows.get(mapping.channelId());
            if (channel != null && channel.getDeviceId() != null)
                existing.put(mapping.externalChannelKey(), channel);
        }
        return existing;
    }

    private static CameraChannelEntity requireCurrentChannel(
            CameraChannelEntity channel, long expected) {
        if (channel == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        if (channel.getVersion() != expected)
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        return channel;
    }

    private Long bindExplicitTarget(
            Long sourceId,
            ImportSelection.Target target,
            List<Selected> selected,
            Map<String, CameraChannelEntity> existing) {
        if (target == null) return null;
        if (selected.size() != 1
                || (target.channelId() == null) != (target.channelVersion() == null))
            throw invalid();
        long deviceId = DecimalInput.id(target.deviceId(), "targetDeviceId");
        var device = devices.selectById(deviceId);
        if (device == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        if (device.getVersion()
                != DecimalInput.version(target.deviceVersion(), "targetDeviceVersion"))
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        String key = selected.getFirst().channel().externalKey();
        var prior = existing.get(key);
        if (prior != null && !Objects.equals(prior.getDeviceId(), deviceId))
            throw BusinessException.error(ErrorCode.CONFLICT);
        if (target.channelId() == null) return deviceId;
        var channel =
                requireCurrentChannel(
                        channels.selectById(DecimalInput.id(target.channelId(), "targetChannelId")),
                        DecimalInput.version(target.channelVersion(), "targetChannelVersion"));
        if (!Objects.equals(channel.getDeviceId(), deviceId)
                || prior != null && !prior.getId().equals(channel.getId()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        if (sourceId != null) {
            String boundKey = bindings.channelKey(sourceId, channel.getId());
            if (boundKey != null
                    && !boundKey.equals(key)
                    && !(boundKey.startsWith("manual:")
                            && "MANUAL".equals(channel.getMappingOrigin())))
                throw BusinessException.error(ErrorCode.CONFLICT);
        }
        existing.put(key, channel);
        return deviceId;
    }

    private void loadExistingProfiles(
            Long sourceId,
            Map<String, CameraChannelEntity> existing,
            Map<Long, List<CameraProfileEntity>> existingProfiles) {
        if (sourceId != null && !existing.isEmpty()) {
            var rows =
                    profiles.selectList(
                            new LambdaQueryWrapper<CameraProfileEntity>()
                                    .eq(CameraProfileEntity::getSourceId, sourceId)
                                    .in(
                                            CameraProfileEntity::getChannelId,
                                            existing.values().stream()
                                                    .map(CameraChannelEntity::getId)
                                                    .toList())
                                    .orderByAsc(CameraProfileEntity::getId));
            if (rows.size() > 8192) throw BusinessException.error(ErrorCode.CONFLICT);
            rows.forEach(
                    p ->
                            existingProfiles
                                    .computeIfAbsent(p.getChannelId(), ignored -> new ArrayList<>())
                                    .add(p));
        }
    }

    private String signProof(
            CameraConnection connection,
            CameraAccessCatalog catalog,
            ImportSelection input,
            List<Selected> selected,
            Map<String, CameraChannelEntity> existing,
            Map<Long, List<CameraProfileEntity>> existingProfiles,
            Map<String, Long> sourceDevices) {
        var normalized =
                selected.stream()
                        .map(
                                s ->
                                        new ImportSelection.Selection(
                                                "c" + s.index(),
                                                s.profileIndexes().stream()
                                                        .map(i -> "p" + i)
                                                        .toList(),
                                                s.defaultIndex() == null
                                                        ? null
                                                        : "p" + s.defaultIndex()))
                        .toList();
        List<Object> existingState = new ArrayList<>();
        existing.forEach(
                (key, c) ->
                        existingState.add(
                                List.of(
                                        key,
                                        c.getId(),
                                        c.getVersion(),
                                        memberships.groupsOf(c.getDeviceId()),
                                        c.getLifecycle(),
                                        existingProfiles.getOrDefault(c.getId(), List.of()).stream()
                                                .map(
                                                        p ->
                                                                List.of(
                                                                        p.getId(),
                                                                        p.getExternalProfileKey(),
                                                                        p.getVersion()))
                                                .toList())));
        return crypto.sign(
                "camera-access-import-selection",
                List.of(
                        connection,
                        catalog,
                        input.withoutConfirmation(normalized),
                        existingState,
                        sourceDevices));
    }

    private static int localIndex(String value, char prefix, int max) {
        if (value == null || !value.matches(prefix + "(?:0|[1-9][0-9]{0,2})")) throw invalid();
        int result = Integer.parseInt(value.substring(1));
        if (result >= max) throw invalid();
        return result;
    }

    static String opaque(String value, int max) {
        if (value == null
                || value.isEmpty()
                || value.codePointCount(0, value.length()) > max
                || value.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        return value;
    }

    private static BusinessException invalid() {
        return CameraSourceRules.invalid();
    }
}

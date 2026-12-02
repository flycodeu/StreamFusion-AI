package com.streamfusion.platform.camera.device.service;

import static com.streamfusion.platform.support.AccessDriverFixtures.profileClassification;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.streamfusion.platform.camera.device.dto.CameraQueryDto;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraAssetRow;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.device.vo.CameraAddressVo;
import com.streamfusion.platform.camera.group.CameraGroupService;
import com.streamfusion.platform.camera.locator.CameraLocatorService;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.camera.scope.CameraAccessService.Visibility;
import com.streamfusion.platform.camera.source.CameraSourceQueries;
import com.streamfusion.platform.camera.status.query.CameraStatusQueryService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CameraAssetQueriesTest {
    private final CameraChannelMapper channels = mock(CameraChannelMapper.class);
    private final CameraDeviceMapper devices = mock(CameraDeviceMapper.class);
    private final CameraAccessService access = mock(CameraAccessService.class);
    private final CameraSourceQueries sources = mock(CameraSourceQueries.class);
    private final CameraLocatorService locators = mock(CameraLocatorService.class);
    private final CameraGroupService groups = mock(CameraGroupService.class);
    private final CameraStatusQueryService status = mock(CameraStatusQueryService.class);
    private final CameraAssetRelations relations = mock(CameraAssetRelations.class);
    private final CameraAssetQueries queries =
            new CameraAssetQueries(
                    channels,
                    devices,
                    access,
                    sources,
                    locators,
                    groups,
                    status,
                    relations,
                    profileClassification());

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void channelListsReuseScopeAndBatchDisplayDataWithoutLoadingProfiles(boolean devicePage) {
        Actor actor = new Actor(7L, false);
        Visibility visibility = new Visibility(false, 7L, List.of(90L, 91L));
        when(access.readActor()).thenReturn(actor);
        when(access.visibility(actor)).thenReturn(visibility);
        var query = new CameraQueryDto();
        query.setName(" Lobby%_! ");
        query.setSourceId("11");
        query.setGroupId("90");
        query.setIncludeDescendants(true);
        query.setAdapterType("RTSP");
        query.setLifecycle("ENABLED");
        when(sources.supportsAdapter("RTSP")).thenReturn(true);
        when(groups.queryGroupIds(90L, true)).thenReturn(List.of(90L, 91L));
        var page = new Page<CameraAssetRow>(2, 20, 31);
        page.setRecords(List.of(row(1L, 11L), row(2L, 11L), row(3L, 12L)));
        var filter =
                new CameraChannelMapper.Filter(
                        "Lobby!%!_!!", 11L, "RTSP", "ENABLED", List.of(90L, 91L));
        if (devicePage) {
            when(devices.visible(10L, visibility)).thenReturn(1L);
            when(channels.pageDeviceChannels(any(), eq(10L), eq(filter), same(visibility)))
                    .thenReturn(page);
        } else {
            when(channels.pageVisible(any(), eq(filter), same(visibility))).thenReturn(page);
        }
        var address = new CameraAddressVo("RTSP", "192.0.2.11", 554);
        when(sources.displayAddresses(List.of(11L, 11L, 12L))).thenReturn(Map.of(11L, address));

        var result = devicePage ? queries.channelsOfDevice("10", query) : queries.page(query);

        assertThat(result.getPage()).isEqualTo(2);
        assertThat(result.getSize()).isEqualTo(20);
        assertThat(result.getTotal()).isEqualTo(31);
        assertThat(result.getItems()).hasSize(3);
        assertThat(result.getItems().get(0).accessAddress()).isEqualTo(address);
        assertThat(result.getItems().get(2).accessAddress()).isNull();
        assertThat(result.getItems())
                .allSatisfy(
                        value -> {
                            assertThat(value.profiles()).isNull();
                            assertThat(value.sourceId()).isNull();
                            assertThat(value.sourceVersion()).isNull();
                            assertThat(value.deviceId()).isNull();
                            assertThat(value.externalChannelKey()).isNull();
                        });
        verify(access).visibility(actor);
        verify(sources).displayAddresses(List.of(11L, 11L, 12L));
        verify(groups, never()).paths(any());
        verifyNoInteractions(relations, locators, status);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void detailKeepsIdentityAndLocatorProjectionBoundToTheActor(boolean admin) {
        Actor actor = new Actor(7L, admin);
        Visibility visibility = new Visibility(admin, 7L, List.of());
        when(access.readActor()).thenReturn(actor);
        when(access.visibility(actor)).thenReturn(visibility);
        var row = row(1L, 11L);
        row.setCreatedAt(LocalDateTime.of(2026, 10, 17, 8, 0));
        when(channels.visible(1L, visibility)).thenReturn(row);
        when(groups.paths(List.of(90L))).thenReturn(Map.of(90L, "Site / Lobby"));
        when(sources.displayAddresses(List.of(11L))).thenReturn(Map.of());
        var profile = new CameraProfileEntity();
        profile.setId(101L);
        profile.setVersion(0L);
        profile.setEnabled(true);
        profile.setUsageHint("MAIN");
        profile.setUsageOrigin("MANUAL");
        when(relations.profiles(1L)).thenReturn(List.of(profile));
        Map<String, Object> locator = Map.of("kind", "RTSP", "valid", true);
        when(locators.summaries(List.of(101L), admin)).thenReturn(Map.of(101L, locator));

        var result = queries.detail("1");

        assertThat(result.sourceId()).isEqualTo(admin ? "11" : null);
        assertThat(result.sourceVersion()).isEqualTo(admin ? "3" : null);
        assertThat(result.deviceId()).isEqualTo(admin ? "10" : null);
        assertThat(result.externalChannelKey()).isEqualTo(admin ? "channel:1" : null);
        assertThat(result.deviceSummary()).isNotNull();
        assertThat(result.createdAt()).isEqualTo(Instant.parse("2026-10-17T00:00:00Z"));
        assertThat(result.profiles())
                .singleElement()
                .satisfies(value -> assertThat(value.locatorSummary()).isEqualTo(locator));
        verify(access).visibility(actor);
        verify(locators).summaries(List.of(101L), admin);
        verifyNoInteractions(status);
    }

    @Test
    void invisibleDetailStopsBeforeAnyProfileOrDisplayHydration() {
        Actor actor = new Actor(7L, false);
        Visibility visibility = new Visibility(false, 7L, List.of());
        when(access.readActor()).thenReturn(actor);
        when(access.visibility(actor)).thenReturn(visibility);

        assertThatThrownBy(() -> queries.detail("1"))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        error -> assertThat(error.code()).isEqualTo(ErrorCode.NOT_FOUND));

        verify(channels).visible(1L, visibility);
        verifyNoInteractions(relations, groups, sources, locators, status);
    }

    private static CameraAssetRow row(long id, long sourceId) {
        var value = new CameraAssetRow();
        value.setId(id);
        value.setName("Camera " + id);
        value.setSourceId(sourceId);
        value.setSourceVersion(3L);
        value.setDeviceId(10L);
        value.setExternalChannelKey("channel:" + id);
        value.setVersion(0L);
        return value;
    }
}

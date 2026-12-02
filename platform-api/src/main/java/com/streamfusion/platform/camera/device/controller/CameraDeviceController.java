package com.streamfusion.platform.camera.device.controller;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.camera.device.dto.CameraDeviceChannelCreateDto;
import com.streamfusion.platform.camera.device.dto.CameraDeviceCreateDto;
import com.streamfusion.platform.camera.device.dto.CameraDeviceUpdateDto;
import com.streamfusion.platform.camera.device.dto.CameraQueryDto;
import com.streamfusion.platform.camera.device.service.CameraAssetRemovalService;
import com.streamfusion.platform.camera.device.service.CameraAssetService;
import com.streamfusion.platform.camera.device.vo.CameraDeviceChannelVo;
import com.streamfusion.platform.camera.device.vo.CameraDeviceDeleteVo;
import com.streamfusion.platform.camera.device.vo.CameraDeviceGroupVo;
import com.streamfusion.platform.camera.device.vo.CameraDeviceVo;
import com.streamfusion.platform.camera.group.CameraDevicePlacementService;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.common.web.VersionHeader;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** 相机物理设备档案控制器，管理整机多通道详情、设备分组归属与级联清理。 */
@Tag(name = "相机设备档案")
@RestController
@RequiredArgsConstructor
@RequestMapping("/camera-devices")
@ModuleAccess("camera")
public class CameraDeviceController {
    private final CameraAssetService service;
    private final CameraAssetRemovalService removal;
    private final CameraDevicePlacementService placements;

    @GetMapping("/{deviceId}/groups")
    public R<CameraDevicePlacementService.Placement> groups(@PathVariable String deviceId) {
        return R.success(placements.get(deviceId));
    }

    @PostMapping("/{deviceId}/groups/preview")
    public R<CameraDevicePlacementService.Preview> previewGroups(
            @PathVariable String deviceId,
            @RequestBody CameraDevicePlacementService.Command input) {
        return R.success(placements.preview(deviceId, input));
    }

    @PutMapping("/{deviceId}/groups")
    public R<CameraDevicePlacementService.Placement> updateGroups(
            @PathVariable String deviceId,
            @RequestBody CameraDevicePlacementService.Command input,
            HttpServletRequest request) {
        return R.success(placements.update(deviceId, input, AuditContextDto.from(request)));
    }

    @GetMapping("/page")
    @Operation(summary = "按设备档案分页，通道数为设备的附属信息")
    public R<PageResultVo<CameraDeviceGroupVo>> page(@ModelAttribute CameraQueryDto query) {
        return R.success(service.devicePage(query));
    }

    @GetMapping("/{deviceId}/channels")
    public R<PageResultVo<CameraDeviceChannelVo>> channels(
            @PathVariable String deviceId, @ModelAttribute CameraQueryDto query) {
        var page = service.channelsOfDevice(deviceId, query);
        return R.success(
                new PageResultVo<>(
                        page.getItems().stream().map(CameraDeviceChannelVo::from).toList(),
                        page.getPage(),
                        page.getSize(),
                        page.getTotal()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "登记本地设备，可同时登记第一路通道")
    public R<Map<String, Object>> create(
            @RequestBody CameraDeviceCreateDto input,
            HttpServletRequest request,
            HttpServletResponse response) {
        var result = service.createDevice(input, AuditContextDto.from(request));
        response.setHeader(
                HttpHeaders.LOCATION,
                request.getContextPath() + "/camera-devices/" + result.get("deviceId"));
        response.setHeader(HttpHeaders.ETAG, VersionHeader.quote((String) result.get("version")));
        return R.success(result);
    }

    @PostMapping("/{deviceId}/channels")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "为设备登记一路通道")
    public R<Map<String, Object>> addChannel(
            @PathVariable String deviceId,
            @RequestBody CameraDeviceChannelCreateDto input,
            HttpServletRequest request) {
        return R.success(service.addChannel(deviceId, input, AuditContextDto.from(request)));
    }

    @GetMapping("/{deviceId}")
    @Operation(summary = "查看本地设备观测档案")
    public R<CameraDeviceVo> detail(@PathVariable String deviceId, HttpServletResponse response) {
        CameraDeviceVo value = service.device(deviceId);
        response.setHeader(HttpHeaders.ETAG, VersionHeader.quote(value.version()));
        return R.success(value);
    }

    @PutMapping("/{deviceId}")
    @Operation(summary = "编辑设备本地名称和备注")
    public R<CameraDeviceVo> update(
            @PathVariable String deviceId,
            @RequestBody CameraDeviceUpdateDto input,
            HttpServletRequest request,
            HttpServletResponse response) {
        CameraDeviceVo value = service.updateDevice(deviceId, input, AuditContextDto.from(request));
        response.setHeader(HttpHeaders.ETAG, VersionHeader.quote(value.version()));
        return R.success(value);
    }

    @GetMapping("/{deviceId}/asset/delete-impact")
    @Operation(summary = "核对整机删除的通道、连接配置及引用；仅超管")
    public R<CameraDeviceDeleteVo> deviceDeleteImpact(
            @PathVariable String deviceId, HttpServletResponse response) {
        var impact = removal.previewDeviceDelete(deviceId);
        response.setHeader(HttpHeaders.ETAG, VersionHeader.quote(impact.revision()));
        return R.success(impact);
    }

    @DeleteMapping("/{deviceId}/asset")
    @Operation(summary = "按已确认的影响在一个事务中删除设备及通道；仅超管")
    public R<Map<String, Boolean>> deleteDeviceAsset(
            @PathVariable String deviceId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String revision,
            HttpServletRequest request) {
        boolean removedSource =
                removal.deleteDeviceAsset(deviceId, revision, AuditContextDto.from(request));
        return R.success(Map.of("removedSource", removedSource));
    }

    @DeleteMapping("/{deviceId}")
    @Operation(summary = "删除无相机引用的本地设备档案")
    public R<Void> delete(
            @PathVariable String deviceId,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            HttpServletRequest request) {
        service.deleteDevice(
                deviceId, VersionHeader.require(ifMatch), AuditContextDto.from(request));
        return R.success();
    }
}

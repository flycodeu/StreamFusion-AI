package com.streamfusion.platform.camera.status.query;

import com.streamfusion.platform.camera.device.vo.CameraAddressVo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "授权范围内的分层状态分页结果")
public record CameraStatusPageVo(
        @Schema(description = "当前页设备状态条目") List<Item> items,
        @Schema(description = "筛选范围内的设备总数") long total,
        @Schema(description = "当前页码（从1开始）") int page,
        @Schema(description = "每页条目数（1-100）") int size,
        @Schema(description = "服务器当前 UTC 时间") Instant serverNow,
        @Schema(description = "当前页状态汇总计数") Summary summary) {
    @Schema(name = "CameraStatusPageSummaryVo", description = "当前页代表码流状态分布计数")
    public record Summary(
            @Schema(description = "当前页条目总数") int total,
            @Schema(description = "连接或收流正常数量") int accessible,
            @Schema(description = "检测失败数量") int failed,
            @Schema(description = "排队或检测中数量") int checking,
            @Schema(description = "配置已变更待重检数量") int stale,
            @Schema(description = "尚无检测记录数量") int unknown,
            @Schema(description = "已停用条目数量") int disabled) {}

    @Schema(name = "CameraStatusPageItemVo", description = "设备通道及所属码流状态")
    public record Item(
            @Schema(description = "通道ID") String channelId,
            @Schema(description = "所属设备ID") String deviceId,
            @Schema(description = "通道名称") String name,
            @Schema(description = "设备名称", nullable = true) String deviceName,
            @Schema(description = "接入地址摘要", nullable = true) CameraAddressVo accessAddress,
            @Schema(description = "配置启用状态") String lifecycle,
            @Schema(description = "默认预览码流ID", nullable = true) String defaultPreviewProfileId,
            @Schema(description = "通道下按检测优先级排序的码流列表") List<Profile> profiles) {}

    @Schema(name = "CameraStatusPageProfileVo", description = "码流分层状态快照")
    public record Profile(
            @Schema(description = "码流ID") String streamProfileId,
            @Schema(description = "码流标签", nullable = true) String name,
            @Schema(description = "码流用途（MAIN/SUB/THIRD/CUSTOM/UNKNOWN）", nullable = true)
                    String streamKind,
            @Schema(description = "是否启用") boolean enabled,
            @Schema(description = "RTSP 控制连接检测状态") CameraStatusLayerVo control,
            @Schema(description = "媒体流接收检测状态") CameraStatusLayerVo media,
            @Schema(description = "上级平台在线状态") CameraStatusLayerVo upstream) {}
}

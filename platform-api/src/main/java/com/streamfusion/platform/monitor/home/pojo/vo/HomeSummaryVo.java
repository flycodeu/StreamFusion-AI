package com.streamfusion.platform.monitor.home.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** 首页工作台轻量聚合响应；各子模块严格按当前账号权限裁剪并独立容错。 */
@Schema(description = "首页工作台聚合数据")
public record HomeSummaryVo(
        @Schema(description = "服务端生成时间") Instant checkedAt,
        @Schema(description = "平台服务连通状态") PlatformSection platform,
        @Schema(description = "可见相机与控制面异常概况") Section<CameraSummary> camera,
        @Schema(description = "预览会话容量概况") Section<PreviewSummary> preview,
        @Schema(description = "在线用户概况") Section<OnlineUsersSummary> onlineUsers) {

    public record Section<T>(
            @Schema(description = "是否具备查看权限") boolean authorized,
            @Schema(description = "区块状态：READY、UNAVAILABLE、DENIED") String status,
            @Schema(description = "不可用原因编码") String reasonCode,
            @Schema(description = "区块数据") T data) {
        public static <T> Section<T> denied() {
            return new Section<>(false, "DENIED", null, null);
        }

        public static <T> Section<T> ready(T data) {
            return new Section<>(true, "READY", null, data);
        }

        public static <T> Section<T> unavailable(String reasonCode) {
            return new Section<>(true, "UNAVAILABLE", reasonCode, null);
        }
    }

    public record PlatformSection(
            @Schema(description = "服务状态：UP") String status,
            @Schema(description = "检查时间") Instant checkedAt) {}

    public record CameraSummary(
            @Schema(description = "可见相机设备数") long visibleDevices,
            @Schema(description = "代表通道连接检查失败的可见设备数") long controlFailedChannels) {}

    public record PreviewSummary(
            @Schema(description = "已占用预览会话数") int occupiedSessions,
            @Schema(description = "最大并发预览会话数") int maxSessions,
            @Schema(description = "剩余可用会话数") int availableSessions) {}

    public record OnlineUsersSummary(@Schema(description = "当前在线会话总数") long onlineCount) {}
}

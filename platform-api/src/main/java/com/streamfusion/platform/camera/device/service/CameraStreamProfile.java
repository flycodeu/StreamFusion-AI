package com.streamfusion.platform.camera.device.service;

/** Profile identity and revision for selecting media without exposing the stored row. */
public record CameraStreamProfile(
        Long id, Long channelId, Long sourceId, Long version, boolean enabled) {}

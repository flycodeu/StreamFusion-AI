package com.streamfusion.platform.camera.device.service;

import java.time.LocalDateTime;

/** Issued inside the camera update transaction while the channel is locked. */
public record CameraRecordingRevoked(long cameraId, LocalDateTime at) {}

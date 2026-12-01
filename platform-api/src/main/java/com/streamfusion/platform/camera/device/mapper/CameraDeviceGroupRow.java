package com.streamfusion.platform.camera.device.mapper;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CameraDeviceGroupRow {
    private Long deviceId;
    private Long version;
    private String lifecycle;
    private String name;
    private boolean identified;
    private String manufacturer;
    private String vendorHint;
    private String model;
    private String sourceDisplayName;
    private String sourceType;
    private Long sourceId;
    private String connectionCategory;
    private long channelCount;
    private long enabledCount;
    private long disabledCount;
    private long pendingCount;
    private Long groupId;
    private long groupCount;
}

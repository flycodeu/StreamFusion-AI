package com.streamfusion.platform.camera.scope.mapper;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CameraChannelScopeRow {
    private Long id;
    private Long deviceId;
    private Long groupId;
    private Long version;
    private String lifecycle;
    private String name;
}

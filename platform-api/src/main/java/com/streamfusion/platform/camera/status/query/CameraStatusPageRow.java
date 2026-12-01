package com.streamfusion.platform.camera.status.query;

import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import lombok.Getter;
import lombok.Setter;

/** Local pagination projection; never exposed as an API entity. */
@Getter
@Setter
public class CameraStatusPageRow extends CameraChannelEntity {
    private String deviceName;
}

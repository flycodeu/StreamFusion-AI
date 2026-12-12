package com.streamfusion.platform.camera.device.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** A stable, independently authorized picture. Profiles never create another channel identity. */
@Getter
@Setter
@TableName("camera_channel")
public class CameraChannelEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long sourceId;
    private Long deviceId;
    private Long defaultPreviewProfileId;
    private String name;
    private String sourceName;
    private String remark;
    private Boolean recordingAllowed;
    private String lifecycle;
    private String mappingOrigin;
    private LocalDateTime catalogObservedAt;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private Long createdBy;
    private Long updatedBy;
}

package com.streamfusion.platform.camera.locator.entity;

import com.baomidou.mybatisplus.annotation.*;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("camera_profile_locator")
public class CameraLocatorEntity {
    @TableId(type = IdType.INPUT)
    private Long profileId;

    private Long sourceId;
    private String locatorKind;
    private String endpointPurpose;

    @TableField(exist = false)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String externalProfileKey;

    private byte[] configCiphertext;
    private byte[] configNonce;
    private byte[] configTag;
    private String configKeyId;
    private byte[] identityDigest;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

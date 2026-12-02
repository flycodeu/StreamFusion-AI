package com.streamfusion.platform.media.ingress.controller;

import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.media.ingress.service.CameraIngressService;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 相机主动推流及 GB28181 接入状态只读查询控制器。 */
@RestController
@RequiredArgsConstructor
@ModuleAccess("camera")
@RequestMapping("/camera-access/ingress")
public class CameraIngressController {
    private final CameraIngressService ingress;
    private final CameraAccessService access;

    @GetMapping
    public R<Map<String, Object>> status() {
        access.requireSuper(access.readActor());
        return R.success(ingress.status());
    }
}

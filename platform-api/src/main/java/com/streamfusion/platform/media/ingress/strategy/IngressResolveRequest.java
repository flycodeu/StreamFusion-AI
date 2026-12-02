package com.streamfusion.platform.media.ingress.strategy;

import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.runtime.service.MediaRuntimeService.ActiveZlm;
import java.net.URI;

/** 相机接入协议解析请求上下文，统一传递当前 ZLM 实例、原始接入地址与鉴权预算。 */
public record IngressResolveRequest(
        ActiveZlm runtime, URI source, Runnable authorization, PreviewDeadline deadline) {}

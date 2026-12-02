package com.streamfusion.platform.media.ingress.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.media.ingress.config.IngressProperties;
import com.streamfusion.platform.media.ingress.gateway.IngressZlmClient;
import com.streamfusion.platform.media.ingress.gb28181.Gb28181Server;
import com.streamfusion.platform.media.ingress.gb28181.GbRtpJournal;
import com.streamfusion.platform.media.ingress.strategy.CrtspPushIngressStrategy;
import com.streamfusion.platform.media.ingress.strategy.Gb28181IngressStrategy;
import com.streamfusion.platform.media.ingress.strategy.IngressProtocolStrategy;
import com.streamfusion.platform.media.ingress.strategy.IngressResolveRequest;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.execution.PreviewRuntimeProvider;
import com.streamfusion.platform.media.runtime.service.MediaRuntimeService.ActiveZlm;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 相机信令与推流接入总协调服务，按协议策略统一分发 CRTSP 主动推流与 GB28181 点播接入。 */
@Service
public final class CameraIngressService implements AutoCloseable {
    private final IngressProperties config;
    private final Gb28181Server sip;
    private final IngressZlmClient zlm;
    private final PreviewRuntimeProvider runtimes;
    private final Map<String, IngressProtocolStrategy> strategies;
    private final ZlmPublishHookServer hookServer;
    private final Gb28181IngressStrategy gbStrategy;
    private final ScheduledThreadPoolExecutor maintenance =
            new ScheduledThreadPoolExecutor(
                    1,
                    r -> {
                        var t = new Thread(r, "camera-ingress-maintenance");
                        t.setDaemon(true);
                        return t;
                    });
    private volatile boolean closed;

    @Autowired
    public CameraIngressService(
            IngressProperties config,
            Gb28181Server sip,
            IngressZlmClient zlm,
            PreviewRuntimeProvider runtimes,
            List<IngressProtocolStrategy> strategyList,
            ZlmPublishHookServer hookServer,
            Gb28181IngressStrategy gbStrategy) {
        this.config = config;
        this.sip = sip;
        this.zlm = zlm;
        this.runtimes = runtimes;
        this.strategies =
                strategyList.stream()
                        .collect(
                                Collectors.toUnmodifiableMap(
                                        IngressProtocolStrategy::protocol, Function.identity()));
        this.hookServer = hookServer;
        this.gbStrategy = gbStrategy;
        maintenance.setRemoveOnCancelPolicy(true);
    }

    public CameraIngressService(
            IngressProperties config,
            Gb28181Server sip,
            IngressZlmClient zlm,
            PreviewRuntimeProvider runtimes,
            GbRtpJournal journal,
            ObjectMapper json) {
        this.config = config;
        this.sip = sip;
        this.zlm = zlm;
        this.runtimes = runtimes;
        var crtsp = new CrtspPushIngressStrategy(config, zlm);
        var gb = new Gb28181IngressStrategy(config, sip, zlm, runtimes, journal);
        this.gbStrategy = gb;
        this.strategies = Map.of(crtsp.protocol(), crtsp, gb.protocol(), gb);
        this.hookServer = new ZlmPublishHookServer(config, json, List.of(crtsp, gb));
        maintenance.setRemoveOnCancelPolicy(true);
    }

    @PostConstruct
    public void start() {
        config.validate();
        if (!config.isEnabled()) return;
        hookServer.start(maintenance);
        maintenance.scheduleWithFixedDelay(gbStrategy::reap, 5, 5, TimeUnit.SECONDS);
    }

    public Map<String, Object> status() {
        return Map.of(
                "enabled",
                config.isEnabled(),
                "gbEnabled",
                config.isEnabled() && sip.ready(),
                "mediaHost",
                config.getMediaHost(),
                "rtspPort",
                config.getRtspPort(),
                "sipPort",
                config.getSipPort(),
                "registeredDevices",
                sip.registeredCount(),
                "activeGbSessions",
                gbStrategy.activeSessionCount(),
                "configuredPushStreams",
                config.getPublishTokens().size());
    }

    public URI resolve(String kind, URI source, Runnable authorization, PreviewDeadline deadline) {
        if (!CameraStreamProtocol.ingress(kind)) return source;
        if (!config.isEnabled() || closed) throw new PreviewFailure("INGRESS_NOT_CONFIGURED");
        if (!config.getMediaHost().equals(source.getHost())
                || (source.getPort() < 0 ? 554 : source.getPort()) != config.getRtspPort())
            throw new PreviewFailure("INGRESS_ORIGIN_REJECTED");
        authorization.run();
        deadline.check();
        ActiveZlm runtime =
                runtimes.activeZlm().orElseThrow(() -> new PreviewFailure("ZLM_NOT_READY"));
        requireConfiguration(runtime, deadline);
        var strategy = strategies.get(kind);
        if (strategy == null) return source;
        return strategy.resolve(
                new IngressResolveRequest(runtime, source, authorization, deadline));
    }

    private void requireConfiguration(ActiveZlm runtime, PreviewDeadline deadline) {
        JsonNode settings = zlm.configuration(runtime, deadline);
        if (settings.path("rtsp.port").asInt() != config.getRtspPort()
                || !"1".equals(settings.path("hook.enable").asText())
                || !("http://127.0.0.1:"
                                + config.getHookPort()
                                + "/publish/"
                                + config.getHookToken())
                        .equals(settings.path("hook.on_publish").asText()))
            throw new PreviewFailure("INGRESS_ZLM_HOOK_NOT_CONFIGURED");
    }

    public boolean authorizedPublish(JsonNode value) {
        return hookServer.authorizedPublish(value);
    }

    @PreDestroy
    @Override
    public synchronized void close() {
        closed = true;
        maintenance.shutdownNow();
        hookServer.close();
        gbStrategy.close();
    }
}

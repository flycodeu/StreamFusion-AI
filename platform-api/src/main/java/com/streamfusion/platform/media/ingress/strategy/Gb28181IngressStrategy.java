package com.streamfusion.platform.media.ingress.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.media.ingress.config.IngressProperties;
import com.streamfusion.platform.media.ingress.gateway.IngressZlmClient;
import com.streamfusion.platform.media.ingress.gb28181.Gb28181Server;
import com.streamfusion.platform.media.ingress.gb28181.GbRtpJournal;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.execution.PreviewRuntimeProvider;
import com.streamfusion.platform.media.runtime.service.MediaRuntimeService.ActiveZlm;
import java.net.URI;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/** GB28181 主动点播收流策略，封装 ZLM RTP 端口分配、SIP INVITE 会话生命周期与超时清理恢复。 */
@Component
public final class Gb28181IngressStrategy implements IngressProtocolStrategy, AutoCloseable {
    private final IngressProperties config;
    private final Gb28181Server sip;
    private final IngressZlmClient zlm;
    private final PreviewRuntimeProvider runtimes;
    private final GbRtpJournal journal;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final String app =
            "sf_gb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private volatile boolean closed;
    private int reaperFailures;

    public Gb28181IngressStrategy(
            IngressProperties config,
            Gb28181Server sip,
            IngressZlmClient zlm,
            PreviewRuntimeProvider runtimes,
            GbRtpJournal journal) {
        this.config = config;
        this.sip = sip;
        this.zlm = zlm;
        this.runtimes = runtimes;
        this.journal = journal;
    }

    @Override
    public String protocol() {
        return "GB28181";
    }

    public int activeSessionCount() {
        return sessions.size();
    }

    @Override
    public boolean ownsApp(String appName) {
        return app.equals(appName);
    }

    @Override
    public boolean authorizePublish(JsonNode value) {
        String id = value.path("stream").asText();
        String ip = value.path("ip").asText();
        for (var session : sessions.values()) {
            if (!session.closing && session.entry.id().equals(id)) {
                var device = config.getDevices().get(session.deviceId);
                return device != null && device.getRemoteIps().contains(ip);
            }
        }
        return false;
    }

    @Override
    public synchronized URI resolve(IngressResolveRequest request) {
        if (!sip.ready()) throw new PreviewFailure("GB_NOT_CONFIGURED");
        reaperFailures = 0; // Explicit request permits another bounded reconciliation cycle.
        ActiveZlm runtime = request.runtime();
        URI source = request.source();
        PreviewDeadline deadline = request.deadline();
        if (sessions.values().stream().anyMatch(s -> !s.entry.matches(runtime)))
            throw new PreviewFailure("GB_RECOVERY_REQUIRED");
        recover(deadline);
        String key = source.getPath();
        var existing = sessions.get(key);
        if (existing != null && existing.closing) {
            cleanup(key, existing);
            existing = null;
        }
        if (existing != null) {
            if (!existing.entry.matches(runtime)
                    || existing.dialog != null && existing.dialog.isAbandoned())
                throw new PreviewFailure("GB_RECOVERY_REQUIRED");
            existing.touched = System.nanoTime();
            return rtsp(existing.entry);
        }
        if (sessions.size() >= config.getMaxSessions())
            throw new PreviewFailure("GB_SESSION_CAPACITY");
        boolean[] slots = new boolean[config.getMaxSessions()];
        for (var session : sessions.values()) slots[session.slot] = true;
        int slot = 0;
        while (slots[slot]) slot++;
        String[] parts = key.split("/");
        String id = UUID.randomUUID().toString().replace("-", "");
        var entry = GbRtpJournal.Entry.of(runtime, app, id);
        var session = new Session(entry, runtime, slot, parts[1]);
        journal.register(entry);
        sessions.put(key, session);
        try {
            request.authorization().run();
            deadline.check();
            long ssrc =
                    Long.parseLong(
                            "0"
                                    + config.getDomain().substring(3, 8)
                                    + String.format(
                                            Locale.ROOT,
                                            "%04d",
                                            Integer.toUnsignedLong(id.hashCode()) % 10000));
            int port = config.getRtpPortStart() + slot * 2;
            var result =
                    zlm.call(
                            runtime,
                            "openRtpServer",
                            Map.of(
                                    "vhost",
                                    "__defaultVhost__",
                                    "app",
                                    app,
                                    "stream_id",
                                    id,
                                    "port",
                                    Integer.toString(port),
                                    "tcp_mode",
                                    Integer.toString(config.getRtpTcpMode()),
                                    "ssrc",
                                    Long.toString(ssrc)),
                            deadline);
            if (result.path("port").asInt(0) != port)
                throw new PreviewFailure("GB_RTP_OPEN_FAILED");
            var receivers = zlm.call(runtime, "listRtpServer", Map.of(), deadline).path("data");
            boolean owned = false;
            if (receivers.isArray())
                for (var receiver : receivers)
                    if (id.equals(receiver.path("stream_id").asText())
                            && app.equals(receiver.path("app").asText())
                            && port == receiver.path("port").asInt()) owned = true;
            if (!owned) throw new PreviewFailure("GB_ZLM_VERSION_UNSUPPORTED");
            session.dialog = sip.invite(parts[1], parts[2], port, ssrc, deadline);
            request.authorization().run();
            deadline.check();
            return rtsp(entry);
        } catch (RuntimeException failure) {
            session.closing = true;
            try {
                cleanup(key, session);
            } catch (RuntimeException pending) {
                logPending("GB_RECOVERY_REQUIRED");
            }
            throw failure;
        }
    }

    public synchronized void reap() {
        if (closed || sessions.isEmpty() || reaperFailures >= 6) return;
        try (var ignored = MDC.putCloseable("traceId", "gb-ingress-reaper")) {
            ActiveZlm runtime = sessions.values().iterator().next().runtime;
            var media =
                    zlm.call(
                                    runtime,
                                    "getMediaList",
                                    Map.of(),
                                    PreviewDeadline.after(Duration.ofSeconds(3)))
                            .path("data");
            if (!media.isArray() && !media.isNull() && !media.isMissingNode())
                throw new PreviewFailure("INGRESS_ZLM_UNAVAILABLE");
            reaperFailures = 0;
            int cleanups = 0;
            for (var item : sessions.entrySet()) {
                var session = item.getValue();
                boolean read = false;
                if (media.isArray())
                    for (var stream : media)
                        if (session.entry.app().equals(stream.path("app").asText())
                                && session.entry.id().equals(stream.path("stream").asText())
                                && stream.path("totalReaderCount").asInt() > 0) read = true;
                if (read) session.touched = System.nanoTime();
                if (session.dialog != null && session.dialog.isAbandoned()
                        || System.nanoTime() - session.touched > TimeUnit.SECONDS.toNanos(30))
                    session.closing = true;
                if (session.closing && session.failures < 6 && cleanups++ < 2) {
                    try {
                        cleanup(item.getKey(), session);
                    } catch (RuntimeException failure) {
                        session.failures++;
                        logPending("GB_RECOVERY_REQUIRED");
                    }
                }
            }
        } catch (RuntimeException failure) {
            reaperFailures++;
            logPending("INGRESS_ZLM_UNAVAILABLE");
        }
    }

    private URI rtsp(GbRtpJournal.Entry entry) {
        return URI.create(
                "rtsp://"
                        + config.getMediaHost()
                        + ":"
                        + config.getRtspPort()
                        + "/"
                        + entry.app()
                        + "/"
                        + entry.id());
    }

    private void recover(PreviewDeadline deadline) {
        Set<GbRtpJournal.Entry> active = new HashSet<>();
        for (var session : sessions.values()) active.add(session.entry);
        for (var entry : journal.entries())
            if (!active.contains(entry)) {
                ActiveZlm runtime =
                        runtimes.recoveryZlm(entry.api(), entry.config())
                                .orElseThrow(() -> new PreviewFailure("GB_RECOVERY_REQUIRED"));
                zlm.close(runtime, entry, deadline);
                journal.exited(entry);
            }
    }

    private synchronized void cleanup(String key, Session session) {
        session.closing = true;
        if (session.dialog != null)
            try {
                sip.bye(session.dialog);
            } catch (RuntimeException signalFailure) {
                /* RTP ownership still requires exact cleanup. */
            }
        zlm.close(session.runtime, session.entry, PreviewDeadline.after(Duration.ofSeconds(4)));
        journal.exited(session.entry);
        sessions.remove(key, session);
    }

    private static void logPending(String reason) {
        String trace = MDC.get("traceId");
        try (var ignored =
                MDC.putCloseable("traceId", trace == null ? "gb-ingress-cleanup" : trace)) {
            LoggerFactory.getLogger(Gb28181IngressStrategy.class)
                    .warn("Camera ingress reconciliation pending reasonCode={}", reason);
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        int attempted = 0;
        for (var entry : List.copyOf(sessions.entrySet())) {
            if (attempted++ >= 2) break;
            try {
                cleanup(entry.getKey(), entry.getValue());
            } catch (RuntimeException pending) {
                logPending("GB_RECOVERY_REQUIRED");
            }
        }
    }

    private static final class Session {
        final GbRtpJournal.Entry entry;
        final ActiveZlm runtime;
        final int slot;
        final String deviceId;
        volatile long touched = System.nanoTime();
        volatile boolean closing;
        volatile int failures;
        volatile Gb28181Server.Dialog dialog;

        Session(GbRtpJournal.Entry entry, ActiveZlm runtime, int slot, String deviceId) {
            this.entry = entry;
            this.runtime = runtime;
            this.slot = slot;
            this.deviceId = deviceId;
        }
    }
}

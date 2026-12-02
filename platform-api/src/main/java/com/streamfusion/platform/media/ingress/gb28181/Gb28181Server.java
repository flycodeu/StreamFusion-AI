package com.streamfusion.platform.media.ingress.gb28181;

import com.streamfusion.platform.media.ingress.config.IngressProperties;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * GB28181 SIP 信令核心服务端，负责 UDP 收发、INVITE/ACK/CANCEL/BYE 对话管理，并将注册与目录状态委托 {@link GbDeviceRegistry}。
 */
@Component
public final class Gb28181Server implements AutoCloseable {
    private final IngressProperties config;
    private final GbSipMessageCodec codec;
    private final GbDeviceRegistry registry;
    private final Map<String, Dialog> dialogs = new ConcurrentHashMap<>();
    private volatile DatagramSocket socket;
    private volatile boolean closed;
    private Thread listener;

    public Gb28181Server(IngressProperties config) {
        this.config = config;
        this.codec = new GbSipMessageCodec(config);
        this.registry = new GbDeviceRegistry(config, this.codec);
    }

    @PostConstruct
    public void start() {
        config.validate();
        if (!config.isEnabled() || !config.isGbEnabled()) return;
        try {
            socket =
                    new DatagramSocket(
                            new InetSocketAddress(config.getSipBindHost(), config.getSipPort()));
            socket.setSoTimeout(1000);
            listener = new Thread(this::listen, "gb28181-sip");
            listener.setDaemon(true);
            listener.start();
        } catch (IOException failure) {
            throw new IllegalStateException("GB_SIP_BIND_FAILED");
        }
    }

    public boolean ready() {
        return socket != null && !closed;
    }

    public int registeredCount() {
        return registry.registeredCount();
    }

    public Dialog invite(
            String deviceId, String channelId, int port, long ssrc, PreviewDeadline deadline) {
        if (!ready()) throw new PreviewFailure("GB_NOT_CONFIGURED");
        var registration = registry.activeRegistration(deviceId);
        if (registration == null) throw new PreviewFailure("GB_DEVICE_NOT_REGISTERED");
        if (!registration.channels.contains(channelId))
            throw new PreviewFailure("GB_CHANNEL_NOT_FOUND");
        if (dialogs.size() >= config.getMaxSessions() + 64)
            throw new PreviewFailure("GB_SESSION_CAPACITY");
        var dialog =
                new Dialog(
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString().replace("-", ""),
                        "z9hG4bK" + UUID.randomUUID().toString().replace("-", ""),
                        deviceId,
                        channelId,
                        registration.remote);
        dialogs.put(dialog.callId, dialog);
        byte[] request = codec.request(dialog, "INVITE", codec.inviteSdp(port, ssrc));
        long started = System.nanoTime();
        long next = started;
        int attempts = 0;
        try {
            while (System.nanoTime() - started < TimeUnit.SECONDS.toNanos(8)) {
                deadline.check();
                if (System.nanoTime() - next >= 0 && attempts < 4) {
                    send(dialog.remote, request);
                    next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500L << attempts++);
                }
                try {
                    var response =
                            dialog.response.get(
                                    Math.min(
                                            TimeUnit.MILLISECONDS.toNanos(100),
                                            deadline.remaining().toNanos()),
                                    TimeUnit.NANOSECONDS);
                    if (!response.start().startsWith("SIP/2.0 200 "))
                        throw new PreviewFailure("GB_INVITE_REJECTED");
                    String answer = new String(response.body(), StandardCharsets.US_ASCII);
                    String transportPattern =
                            config.getRtpTcpMode() == 1 ? "TCP/RTP/AVP" : "RTP/AVP";
                    var mediaLine =
                            java.util.regex.Pattern.compile(
                                            "(?m)^m=video ([0-9]{1,5}) "
                                                    + transportPattern
                                                    + " 96\\r?$")
                                    .matcher(answer);
                    if (!mediaLine.find()
                            || Integer.parseInt(mediaLine.group(1)) < 1
                            || Integer.parseInt(mediaLine.group(1)) > 65535
                            || !answer.contains("a=rtpmap:96 PS/90000")
                            || config.getRtpTcpMode() == 1 && !answer.contains("a=setup:active"))
                        throw new PreviewFailure("GB_SDP_UNSUPPORTED");
                    return dialog;
                } catch (TimeoutException waiting) {
                    // Poll until finite INVITE budget elapses.
                } catch (ExecutionException failure) {
                    throw new PreviewFailure("GB_INVITE_REJECTED");
                }
            }
            throw new PreviewFailure("GB_INVITE_TIMEOUT");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            abandon(dialog);
            throw new PreviewFailure("CANCELLED");
        } catch (RuntimeException failure) {
            abandon(dialog);
            throw failure;
        }
    }

    private void abandon(Dialog dialog) {
        dialog.abandoned = true;
        dialog.retireAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(32);
        try {
            send(
                    dialog.remote,
                    codec.request(dialog, dialog.remoteTo == null ? "CANCEL" : "BYE", ""));
        } catch (RuntimeException unavailable) {
            /* Keep the original failure and retired dialog for a late final response. */
        }
    }

    public void bye(Dialog dialog) {
        if (dialog == null) return;
        dialog.abandoned = true;
        dialog.retireAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(32);
        send(dialog.remote, codec.request(dialog, "BYE", ""));
    }

    private void listen() {
        long nextWarning = 0;
        while (!closed) {
            long now = System.nanoTime();
            registry.pruneExpired(now);
            dialogs.values().removeIf(d -> d.retireAt != 0 && now - d.retireAt >= 0);
            try {
                byte[] bytes = new byte[65508];
                var packet = new DatagramPacket(bytes, bytes.length);
                socket.receive(packet);
                handle(
                        Arrays.copyOf(bytes, packet.getLength()),
                        (InetSocketAddress) packet.getSocketAddress());
            } catch (java.net.SocketTimeoutException idle) {
                // Expiry runs for busy and idle sockets alike.
            } catch (IOException | RuntimeException failure) {
                if (!closed && System.nanoTime() - nextWarning >= 0) {
                    try (var ignored = MDC.putCloseable("traceId", "gb-sip")) {
                        LoggerFactory.getLogger(getClass())
                                .warn("GB SIP datagram rejected reasonCode=GB_SIGNAL_INVALID");
                    }
                    nextWarning = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                }
            }
        }
    }

    public void handle(byte[] bytes, InetSocketAddress remote) {
        if (config.getDevices().values().stream()
                .noneMatch(d -> d.getRemoteIps().contains(remote.getAddress().getHostAddress())))
            return;
        GbSipMessage message = GbSipMessage.parse(bytes);
        if ("RESPONSE".equals(message.method())) {
            handleResponse(message, remote);
            return;
        }
        String id = message.fromId();
        var device = config.getDevices().get(id);
        if (device == null || !device.getRemoteIps().contains(remote.getAddress().getHostAddress()))
            return;
        if ("REGISTER".equals(message.method())) {
            registry.handleRegister(message, remote, id, device, this::send);
            return;
        }
        var registration = registry.activeRegistration(id);
        if (registration == null || !registration.remote.equals(remote)) {
            send(remote, codec.reply(message, remote, 403, "Forbidden", ""));
            return;
        }
        if ("MESSAGE".equals(message.method())) {
            registry.handleMessage(message, remote, registration, device, this::send);
        } else if ("BYE".equals(message.method())) {
            var dialog = dialogs.get(message.header("call-id"));
            if (dialog != null && dialog.remote.equals(remote)) dialog.abandoned = true;
            send(remote, codec.reply(message, remote, 200, "OK", ""));
        } else {
            send(remote, codec.reply(message, remote, 405, "Method Not Allowed", ""));
        }
    }

    private void handleResponse(GbSipMessage message, InetSocketAddress remote) {
        var dialog = dialogs.get(message.header("call-id"));
        if (dialog == null
                || !dialog.remote.equals(remote)
                || !"1 INVITE".equals(message.header("cseq"))) return;
        if (message.start().matches("SIP/2.0 [2-6][0-9]{2} .*")) {
            if (!message.header("to").contains(";tag=")) return;
            if (!message.header("from").contains(";tag=" + dialog.tag)
                    || !message.header("via").contains("branch=" + dialog.branch)) return;
            dialog.transactionAck = !message.start().startsWith("SIP/2.0 2");
            dialog.remoteTo = message.header("to");
            send(remote, codec.request(dialog, "ACK", ""));
            dialog.response.complete(message);
            if (dialog.abandoned && message.start().startsWith("SIP/2.0 200 "))
                send(remote, codec.request(dialog, "BYE", ""));
        }
    }

    private void send(InetSocketAddress remote, byte[] bytes) {
        DatagramSocket active = socket;
        if (closed || active == null) return;
        try {
            active.send(new DatagramPacket(bytes, bytes.length, remote));
        } catch (IOException failure) {
            throw new PreviewFailure("GB_SIGNAL_UNAVAILABLE");
        }
    }

    public static final class Dialog {
        final String callId, tag, branch, device, channel;
        final InetSocketAddress remote;
        final CompletableFuture<GbSipMessage> response = new CompletableFuture<>();
        volatile String remoteTo;
        volatile boolean abandoned;
        volatile boolean transactionAck;
        volatile long retireAt;

        public Dialog(
                String callId,
                String tag,
                String branch,
                String device,
                String channel,
                InetSocketAddress remote) {
            this.callId = callId;
            this.tag = tag;
            this.branch = branch;
            this.device = device;
            this.channel = channel;
            this.remote = remote;
        }

        public boolean isAbandoned() {
            return abandoned;
        }

        @Override
        public String toString() {
            return "GbDialog[redacted]";
        }
    }

    @PreDestroy
    @Override
    public void close() {
        if (closed) return;
        for (var dialog : dialogs.values())
            if (!dialog.abandoned)
                try {
                    bye(dialog);
                } catch (RuntimeException ignored) {
                }
        closed = true;
        if (socket != null) socket.close();
        if (listener != null)
            try {
                listener.join(1500);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
        for (var dialog : dialogs.values())
            dialog.response.completeExceptionally(new PreviewFailure("GB_SIGNAL_UNAVAILABLE"));
        registry.clear();
        dialogs.clear();
    }
}

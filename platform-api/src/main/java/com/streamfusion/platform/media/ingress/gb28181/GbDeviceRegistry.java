package com.streamfusion.platform.media.ingress.gb28181;

import com.streamfusion.platform.media.ingress.config.IngressProperties;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** 维护 GB28181 设备注册状态、Digest 挑战窗口、心跳保活与目录通道清单。 */
final class GbDeviceRegistry {
    private record Challenge(String nonce, long expires) {
        @Override
        public String toString() {
            return "Challenge[redacted]";
        }
    }

    static final class Registration {
        final InetSocketAddress remote;
        final long expires;
        volatile long lastSeen = System.nanoTime();
        final Set<String> channels = ConcurrentHashMap.newKeySet();

        Registration(InetSocketAddress remote, long expires) {
            this.remote = remote;
            this.expires = expires;
        }
    }

    private final IngressProperties config;
    private final GbSipMessageCodec codec;
    private final Map<String, Registration> registrations = new ConcurrentHashMap<>();
    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();

    GbDeviceRegistry(IngressProperties config, GbSipMessageCodec codec) {
        this.config = config;
        this.codec = codec;
    }

    void pruneExpired(long now) {
        challenges.values().removeIf(c -> now - c.expires >= 0);
        registrations.values().removeIf(r -> now - r.expires >= 0);
    }

    int registeredCount() {
        return (int) registrations.values().stream().filter(this::fresh).count();
    }

    Registration activeRegistration(String deviceId) {
        var registration = registrations.get(deviceId);
        return registration != null && fresh(registration) ? registration : null;
    }

    boolean fresh(Registration registration) {
        long now = System.nanoTime();
        return now - registration.expires < 0
                && now - registration.lastSeen < TimeUnit.SECONDS.toNanos(90);
    }

    void handleRegister(
            GbSipMessage message,
            InetSocketAddress remote,
            String id,
            IngressProperties.Device device,
            BiConsumer<InetSocketAddress, byte[]> sender) {
        String key = id + "/" + remote;
        var challenge = challenges.get(key);
        String uri = message.start().split(" ", 3)[1];
        if (challenge == null
                || System.nanoTime() - challenge.expires >= 0
                || !GbDigest.verify(
                        message.header("authorization"),
                        id,
                        device.getPassword(),
                        config.getDomain(),
                        challenge.nonce,
                        uri)) {
            if (challenges.size() >= 256 && !challenges.containsKey(key)) return;
            String nonce = UUID.randomUUID().toString().replace("-", "");
            challenges.put(
                    key, new Challenge(nonce, System.nanoTime() + TimeUnit.SECONDS.toNanos(60)));
            sender.accept(
                    remote,
                    codec.reply(
                            message,
                            remote,
                            401,
                            "Unauthorized",
                            "WWW-Authenticate: Digest realm=\""
                                    + config.getDomain()
                                    + "\", nonce=\""
                                    + nonce
                                    + "\", algorithm=MD5, qop=\"auth\"\r\n"));
            return;
        }
        challenges.remove(key, challenge);
        int expires;
        try {
            expires = Integer.parseInt(message.headers().getOrDefault("expires", "3600"));
        } catch (NumberFormatException failure) {
            sender.accept(remote, codec.reply(message, remote, 400, "Bad Request", ""));
            return;
        }
        if (expires == 0) registrations.remove(id);
        else {
            expires = Math.max(60, Math.min(3600, expires));
            var old = registrations.get(id);
            var registration =
                    new Registration(remote, System.nanoTime() + TimeUnit.SECONDS.toNanos(expires));
            if (old != null && old.remote.equals(remote))
                registration.channels.addAll(old.channels);
            registrations.put(id, registration);
        }
        sender.accept(
                remote, codec.reply(message, remote, 200, "OK", "Expires: " + expires + "\r\n"));
        if (expires > 0) {
            var catalog =
                    new Gb28181Server.Dialog(
                            UUID.randomUUID().toString(),
                            UUID.randomUUID().toString().replace("-", ""),
                            "z9hG4bK" + UUID.randomUUID(),
                            id,
                            id,
                            remote);
            sender.accept(
                    remote,
                    codec.request(
                            catalog,
                            "MESSAGE",
                            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Query><CmdType>Catalog</CmdType><SN>1</SN><DeviceID>"
                                    + id
                                    + "</DeviceID></Query>"));
        }
    }

    void handleMessage(
            GbSipMessage message,
            InetSocketAddress remote,
            Registration registration,
            IngressProperties.Device device,
            BiConsumer<InetSocketAddress, byte[]> sender) {
        var xml = message.xml();
        String command = GbSipMessage.text(xml, "CmdType");
        if ("Keepalive".equals(command)) registration.lastSeen = System.nanoTime();
        else if ("Catalog".equals(command)) {
            var items = xml.getElementsByTagName("Item");
            if (items.getLength() > 256) throw new IllegalArgumentException("GB_CATALOG_TOO_LARGE");
            for (int i = 0; i < items.getLength(); i++) {
                var ids = ((org.w3c.dom.Element) items.item(i)).getElementsByTagName("DeviceID");
                if (ids.getLength() != 1) continue;
                String channel = ids.item(0).getTextContent().strip();
                if (channel.matches("[0-9]{20}")
                        && (device.getChannels().isEmpty()
                                || device.getChannels().contains(channel))
                        && registration.channels.size() < 256) registration.channels.add(channel);
            }
        } else {
            sender.accept(remote, codec.reply(message, remote, 400, "Bad Request", ""));
            return;
        }
        sender.accept(remote, codec.reply(message, remote, 200, "OK", ""));
    }

    void clear() {
        registrations.clear();
        challenges.clear();
    }
}

package com.streamfusion.platform.media.ingress.gb28181;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/** 构造 GB28181 SIP 请求/响应报文与 INVITE SDP 载荷。 */
final class GbSipMessageCodec {
    private final com.streamfusion.platform.media.ingress.config.IngressProperties config;

    GbSipMessageCodec(com.streamfusion.platform.media.ingress.config.IngressProperties config) {
        this.config = config;
    }

    String inviteSdp(int port, long ssrc) {
        String transport = config.getRtpTcpMode() == 1 ? "TCP/RTP/AVP" : "RTP/AVP";
        return "v=0\r\no="
                + config.getServerId()
                + " 0 0 IN IP4 "
                + config.getMediaHost()
                + "\r\ns=Play\r\nc=IN IP4 "
                + config.getMediaHost()
                + "\r\nt=0 0\r\nm=video "
                + port
                + " "
                + transport
                + " 96\r\na=recvonly\r\na=rtpmap:96 PS/90000\r\n"
                + (config.getRtpTcpMode() == 1 ? "a=setup:passive\r\na=connection:new\r\n" : "")
                + "y="
                + String.format(Locale.ROOT, "%010d", ssrc)
                + "\r\n";
    }

    byte[] reply(
            GbSipMessage message,
            InetSocketAddress remote,
            int status,
            String reason,
            String extra) {
        String to = message.header("to");
        if (!to.contains(";tag=")) to += ";tag=sf-gb";
        String via =
                message.header("via")
                        .replaceAll(";rport(?:=[0-9]+)?(?=;|$)", ";rport=" + remote.getPort());
        return ("SIP/2.0 "
                        + status
                        + " "
                        + reason
                        + "\r\nVia: "
                        + via
                        + "\r\nFrom: "
                        + message.header("from")
                        + "\r\nTo: "
                        + to
                        + "\r\nCall-ID: "
                        + message.header("call-id")
                        + "\r\nCSeq: "
                        + message.header("cseq")
                        + "\r\n"
                        + extra
                        + "Content-Length: 0\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    byte[] request(Gb28181Server.Dialog dialog, String method, String body) {
        String target =
                "sip:"
                        + dialog.channel
                        + "@"
                        + dialog.remote.getAddress().getHostAddress()
                        + ":"
                        + dialog.remote.getPort();
        String local = config.getSipAdvertisedHost() + ":" + config.getSipPort();
        String to = dialog.remoteTo == null ? "<" + target + ">" : dialog.remoteTo;
        String branch =
                "INVITE".equals(method)
                                || "CANCEL".equals(method)
                                || "ACK".equals(method) && dialog.transactionAck
                        ? dialog.branch
                        : "z9hG4bK" + UUID.randomUUID().toString().replace("-", "");
        return (method
                        + " "
                        + target
                        + " SIP/2.0\r\nVia: SIP/2.0/UDP "
                        + local
                        + ";rport;branch="
                        + branch
                        + "\r\nFrom: <sip:"
                        + config.getServerId()
                        + "@"
                        + config.getDomain()
                        + ">;tag="
                        + dialog.tag
                        + "\r\nTo: "
                        + to
                        + "\r\nCall-ID: "
                        + dialog.callId
                        + "\r\nCSeq: "
                        + ("BYE".equals(method) ? 2 : 1)
                        + " "
                        + method
                        + "\r\nContact: <sip:"
                        + config.getServerId()
                        + "@"
                        + local
                        + ">\r\nMax-Forwards: 70\r\n"
                        + ("INVITE".equals(method)
                                ? "Subject: "
                                        + dialog.channel
                                        + ":0,"
                                        + config.getServerId()
                                        + ":0\r\n"
                                : "")
                        + (body.isEmpty()
                                ? ""
                                : "Content-Type: "
                                        + ("INVITE".equals(method)
                                                ? "application/sdp"
                                                : "Application/MANSCDP+xml")
                                        + "\r\n")
                        + "Content-Length: "
                        + body.getBytes(StandardCharsets.UTF_8).length
                        + "\r\n\r\n"
                        + body)
                .getBytes(StandardCharsets.UTF_8);
    }
}

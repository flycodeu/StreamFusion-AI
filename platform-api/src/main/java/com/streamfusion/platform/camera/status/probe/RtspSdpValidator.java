package com.streamfusion.platform.camera.status.probe;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** 严格校验 RTSP DESCRIBE 200 OK 返回的 UTF-8 SDP 描述是否包含有效视频流媒体描述。 */
final class RtspSdpValidator {
    private RtspSdpValidator() {}

    static boolean isVideoSdp(RtspResponseParser.Response response, int maxLineBytes) {
        String type = response.headers().get("content-type");
        if (type == null || !type.split(";", 2)[0].strip().equalsIgnoreCase("application/sdp"))
            return false;
        String body;
        try {
            body =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(response.body()))
                            .toString();
        } catch (CharacterCodingException ex) {
            return false;
        }
        String[] lines = body.split("\\r?\\n", -1);
        if (lines.length < 5 || !lines[0].equals("v=0")) return false;
        boolean origin = false, session = false, timing = false, media = false, video = false;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) {
                if (i != lines.length - 1) return false;
                continue;
            }
            if (line.getBytes(StandardCharsets.UTF_8).length > maxLineBytes
                    || line.length() < 2
                    || line.charAt(1) != '='
                    || line.charAt(0) < 'a'
                    || line.charAt(0) > 'z'
                    || line.codePoints().anyMatch(Character::isISOControl)) return false;
            if (line.startsWith("v=")) return false;
            if (line.startsWith("o=")) {
                if (origin || session || timing || media || !validOrigin(line.substring(2)))
                    return false;
                origin = true;
            } else if (line.startsWith("s=")) {
                if (!origin || session || timing || media || line.length() == 2) return false;
                session = true;
            } else if (line.startsWith("t=")) {
                String[] fields = line.substring(2).split(" ", -1);
                if (!session
                        || media
                        || fields.length != 2
                        || !unsigned64(fields[0])
                        || !unsigned64(fields[1])) return false;
                timing = true;
            } else if (line.startsWith("m=")) {
                if (!timing || !validMedia(line.substring(2))) return false;
                media = true;
                if (line.startsWith("m=video ")) video = true;
            }
        }
        return origin && session && timing && video;
    }

    private static boolean validOrigin(String origin) {
        String[] fields = origin.split(" ", -1);
        return fields.length == 6
                && !fields[0].isBlank()
                && unsigned64(fields[1])
                && unsigned64(fields[2])
                && fields[3].equals("IN")
                && (fields[4].equals("IP4") || fields[4].equals("IP6"))
                && !fields[5].isBlank()
                && fields[5].codePoints().noneMatch(Character::isWhitespace)
                && validOriginAddress(fields[4], fields[5]);
    }

    private static boolean validOriginAddress(String family, String value) {
        if (value.indexOf(':') >= 0) return family.equals("IP6") && validIpv6(value);
        if (value.matches("[0-9.]+")) return family.equals("IP4") && validIpv4(value);
        // SDP origin may be a FQDN; descriptive only and never resolved to connect.
        return value.length() <= 253
                && value.matches(
                        "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                                + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.?");
    }

    private static boolean validIpv4(String value) {
        String[] octets = value.split("\\.", -1);
        if (octets.length != 4) return false;
        for (String octet : octets) if (!boundedNumber(octet, 0, 255)) return false;
        return true;
    }

    private static boolean validIpv6(String value) {
        if (!value.matches("[0-9A-Fa-f:.]+")) return false;
        try {
            return URI.create("rtsp://[" + value + "]/").getHost() != null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean validMedia(String media) {
        String[] fields = media.split(" ", -1);
        if (fields.length < 4 || !fields[0].matches("[A-Za-z][A-Za-z0-9-]*")) return false;
        String[] port = fields[1].split("/", -1);
        if (port.length > 2
                || !boundedNumber(port[0], 0, 65535)
                || (port.length == 2 && !boundedNumber(port[1], 1, 65535))) return false;
        if (!fields[2].matches("RTP/(?:AVP|AVPF|SAVP|SAVPF)")) return false;
        for (int i = 3; i < fields.length; i++) if (!boundedNumber(fields[i], 0, 127)) return false;
        return true;
    }

    private static boolean unsigned64(String value) {
        if (!value.matches("[0-9]{1,20}")) return false;
        try {
            Long.parseUnsignedLong(value);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean boundedNumber(String value, int minimum, int maximum) {
        if (!value.matches("[0-9]{1,5}")) return false;
        int number = Integer.parseInt(value);
        return number >= minimum && number <= maximum;
    }
}

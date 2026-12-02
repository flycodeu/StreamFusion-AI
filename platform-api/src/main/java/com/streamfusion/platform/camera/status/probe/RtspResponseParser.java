package com.streamfusion.platform.camera.status.probe;

import com.streamfusion.platform.camera.status.probe.CameraProbeResult.Outcome;
import com.streamfusion.platform.camera.status.probe.RtspDescribeProbe.Failure;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** 有界解析 RTSP/1.0 响应报文头、CSeq 与 Content-Length 报文体。 */
final class RtspResponseParser {
    record Response(int status, Map<String, String> headers, byte[] body) {}

    private RtspResponseParser() {}

    static Response read(InputStream input, int sequence, RtspDescribeProbe.Limits limits)
            throws IOException {
        int[] count = {0};
        String status = line(input, count, limits);
        if (status.startsWith("RTSP/") && !status.startsWith("RTSP/1.0 "))
            throw new Failure(Outcome.UNSUPPORTED, "RTSP_UNSUPPORTED");
        if (!status.matches("RTSP/1\\.0 [1-5][0-9]{2}(?: [\\x20-\\x7e]*)?"))
            throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
        int code = Integer.parseInt(status.substring(9, 12));
        Map<String, String> headers = new HashMap<>();
        while (true) {
            String value = line(input, count, limits);
            if (value.isEmpty()) break;
            int colon = value.indexOf(':');
            if (colon < 1) throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
            String name = value.substring(0, colon).toLowerCase(Locale.ROOT);
            if (!name.matches("[a-z0-9-]+"))
                throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
            if (headers.putIfAbsent(name, value.substring(colon + 1).strip()) != null) {
                if (code == 401 && name.equals("www-authenticate"))
                    throw new Failure(Outcome.UNSUPPORTED, "AUTH_UNSUPPORTED");
                throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
            }
        }
        if (!Integer.toString(sequence).equals(headers.get("cseq")))
            throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
        int length = 0;
        if (headers.containsKey("content-length")) {
            String raw = headers.get("content-length");
            try {
                if (!raw.matches("[0-9]+")) throw new NumberFormatException();
                length = Integer.parseInt(raw);
            } catch (NumberFormatException ex) {
                throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
            }
            if (length > limits.maxBodyBytes()) throw new Failure(Outcome.FAILED, "RESPONSE_LIMIT");
        }
        byte[] body = input.readNBytes(length);
        if (body.length != length) throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
        return new Response(code, headers, body);
    }

    private static String line(InputStream input, int[] total, RtspDescribeProbe.Limits limits)
            throws IOException {
        var bytes = new ByteArrayOutputStream();
        boolean carriage = false;
        while (true) {
            int next = input.read();
            if (next < 0) throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
            if (++total[0] > limits.maxHeaderBytes()
                    || bytes.size() + (carriage ? 1 : 0) >= limits.maxLineBytes())
                throw new Failure(Outcome.FAILED, "RESPONSE_LIMIT");
            if (carriage) {
                if (next != '\n') throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
                return bytes.toString(StandardCharsets.US_ASCII);
            }
            if (next == '\r') carriage = true;
            else {
                if (next != '\t' && (next < 32 || next > 126))
                    throw new Failure(Outcome.FAILED, "RTSP_INVALID_RESPONSE");
                bytes.write(next);
            }
        }
    }
}

package com.streamfusion.platform.algorithm.result;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

/** Local HTTP fixture behind the production signed S3 client. */
final class VideoEvidenceStoreStub implements AutoCloseable {
    private final HttpServer server;
    private final AtomicInteger reads = new AtomicInteger();
    volatile Runnable onHead;
    private volatile String etag = "\"fixture-1\"";

    VideoEvidenceStoreStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
    }

    String endpoint() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    int requests() {
        return reads.get();
    }

    void changeEtag() {
        etag = "\"changed\"";
    }

    void serve(String key, String contentType, byte[] data) {
        server.createContext(
                "/fixture-results/" + key,
                ex -> {
                    try (ex) {
                        reads.incrementAndGet();
                        ex.getResponseHeaders().set("ETag", etag);
                        ex.getResponseHeaders()
                                .set("Last-Modified", "Mon, 07 Dec 2026 10:00:00 GMT");
                        ex.getResponseHeaders().set("Content-Type", contentType);
                        String range = ex.getRequestHeaders().getFirst("Range");
                        if ("HEAD".equals(ex.getRequestMethod())) {
                            if (onHead != null) onHead.run();
                            ex.getResponseHeaders()
                                    .set("Content-Length", Integer.toString(data.length));
                            ex.sendResponseHeaders(200, -1);
                        } else if (!etag.equals(ex.getRequestHeaders().getFirst("If-Match"))) {
                            ex.sendResponseHeaders(412, -1);
                        } else if (range != null) {
                            ex.getResponseHeaders()
                                    .set("Content-Range", "bytes 4-13/" + data.length);
                            ex.sendResponseHeaders(206, 10);
                            ex.getResponseBody().write(data, 4, 10);
                        } else {
                            ex.sendResponseHeaders(200, data.length);
                            ex.getResponseBody().write(data);
                        }
                    }
                });
    }

    @Override
    public void close() {
        server.stop(0);
    }
}

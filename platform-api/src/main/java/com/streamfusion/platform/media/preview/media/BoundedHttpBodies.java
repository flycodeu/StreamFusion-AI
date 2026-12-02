package com.streamfusion.platform.media.preview.media;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** 流式有界 HTTP 响应体读取与表单编码公共工具，防止远端返回超大响应耗尽内存。 */
public final class BoundedHttpBodies {
    private BoundedHttpBodies() {}

    public static HttpResponse.BodyHandler<byte[]> handler(
            int maxBytes, Supplier<? extends Throwable> onOverflow) {
        return ignored -> subscriber(maxBytes, onOverflow);
    }

    public static HttpResponse.BodySubscriber<byte[]> subscriber(
            int maxBytes, Supplier<? extends Throwable> onOverflow) {
        return new HttpResponse.BodySubscriber<>() {
            private final CompletableFuture<byte[]> result = new CompletableFuture<>();
            private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            private Flow.Subscription subscription;

            @Override
            public CompletionStage<byte[]> getBody() {
                return result;
            }

            @Override
            public void onSubscribe(Flow.Subscription value) {
                subscription = value;
                subscription.request(1);
            }

            @Override
            public void onNext(List<ByteBuffer> buffers) {
                for (var buffer : buffers) {
                    if (bytes.size() + buffer.remaining() > maxBytes) {
                        subscription.cancel();
                        result.completeExceptionally(onOverflow.get());
                        return;
                    }
                    byte[] chunk = new byte[buffer.remaining()];
                    buffer.get(chunk);
                    bytes.writeBytes(chunk);
                }
                subscription.request(1);
            }

            @Override
            public void onError(Throwable failure) {
                result.completeExceptionally(failure);
            }

            @Override
            public void onComplete() {
                result.complete(bytes.toByteArray());
            }
        };
    }

    public static String formEncode(Map<String, String> values) {
        return values.entrySet().stream()
                .map(
                        e ->
                                URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                                        + "="
                                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }
}

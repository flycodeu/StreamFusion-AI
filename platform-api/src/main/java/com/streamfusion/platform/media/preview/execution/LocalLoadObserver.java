package com.streamfusion.platform.media.preview.execution;

import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.media.PreviewMediaGateway;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** 本地预览执行器的周期性带宽/资源准入保护采样器。 */
final class LocalLoadObserver {
    private final PreviewAdmissionProtection protection = new PreviewAdmissionProtection();
    private final PreviewMediaGateway media;
    private volatile PreviewBudget capacity = PreviewBudget.defaults(64, 64);
    private int observationCursor;
    private long nextObservation;

    LocalLoadObserver(PreviewMediaGateway media) {
        this.media = media;
    }

    void budget(PreviewBudget budget) {
        this.capacity = budget;
    }

    PreviewAdmissionProtection.Observation protection() {
        return protection.observation();
    }

    String blockingReason() {
        return protection.reason();
    }

    synchronized void observeLoad(
            BooleanSupplier stopping, List<LocalPreviewExecutor.LocalViewer> active) {
        long now = System.nanoTime();
        if (stopping.getAsBoolean() || now < nextObservation) return;
        nextObservation = now + TimeUnit.SECONDS.toNanos(5);
        protection.sampleHost();
        var keys = new HashSet<String>();
        for (var v : active) {
            keys.add(v.id);
            if (v.upstream != null) keys.add(v.upstream.stream.id());
        }
        protection.retain(keys);
        var sampled = new HashSet<String>();
        var deadline = PreviewDeadline.after(Duration.ofSeconds(2));
        for (int i = 0; i < Math.min(4, active.size()) && !stopping.getAsBoolean(); i++) {
            var v = active.get(Math.floorMod(observationCursor++, active.size()));
            try {
                if (v.upstream != null
                        && v.upstream.established
                        && sampled.add(v.upstream.stream.id())) {
                    var stream = v.upstream.stream;
                    protection.sampleBandwidth(
                            stream.id(),
                            media.stats(stream, stream.id(), deadline).mediaKbps(),
                            capacity.sourceUpperKbps());
                }
                if (v.stream != null)
                    protection.sampleBandwidth(
                            v.id,
                            media.stats(v.stream, v.stream.id(), deadline).mediaKbps(),
                            capacity.outputUpperKbps());
                deadline.check();
            } catch (RuntimeException unavailable) {
                break;
            }
        }
    }
}

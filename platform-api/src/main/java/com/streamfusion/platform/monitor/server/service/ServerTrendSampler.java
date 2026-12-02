package com.streamfusion.platform.monitor.server.service;

import com.streamfusion.platform.monitor.server.config.ServerMonitorProperties;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Periodically refreshes the bounded host/JVM snapshot inside a live web server so the 30-minute
 * resource trend builds up even before an operator opens the overview dashboard.
 */
@Component
@RequiredArgsConstructor
public class ServerTrendSampler {
    private static final long MIN_INTERVAL_MILLIS = 30_000L;
    private static final long INITIAL_DELAY_MILLIS = 5_000L;

    private final ServerMonitorService monitor;
    private final ServerMonitorProperties properties;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile ScheduledExecutorService scheduler;

    @EventListener(ApplicationReadyEvent.class)
    public void onReady(ApplicationReadyEvent event) {
        if (!(event.getApplicationContext() instanceof WebServerApplicationContext)) return;
        if (!started.compareAndSet(false, true)) return;
        long intervalMillis = Math.max(MIN_INTERVAL_MILLIS, properties.cacheTtl().toMillis());
        ScheduledExecutorService executor =
                Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().daemon().name("server-trend-sampler", 0).factory());
        scheduler = executor;
        executor.scheduleWithFixedDelay(
                this::sampleSafely, INITIAL_DELAY_MILLIS, intervalMillis, TimeUnit.MILLISECONDS);
    }

    private void sampleSafely() {
        try {
            monitor.snapshot();
        } catch (RuntimeException ignored) {
            // ServerMonitorService isolates collection failures into stale/unavailable snapshots.
        }
    }

    @PreDestroy
    public void close() {
        ScheduledExecutorService executor = scheduler;
        if (executor != null) {
            executor.shutdownNow();
        }
    }
}

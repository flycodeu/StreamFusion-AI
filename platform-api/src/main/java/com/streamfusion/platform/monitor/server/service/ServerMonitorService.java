package com.streamfusion.platform.monitor.server.service;

import com.streamfusion.platform.monitor.server.config.ServerMonitorProperties;
import com.streamfusion.platform.monitor.server.pojo.vo.ResourceTrendPoint;
import com.streamfusion.platform.monitor.server.pojo.vo.ServerSnapshotVo;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;

/** One collector and a one-task handoff bound; concurrent reads share one response deadline. */
@Service
public class ServerMonitorService {
    private static final Duration TREND_WINDOW = Duration.ofMinutes(30);
    private static final int MAX_TREND_POINTS = 60;

    private final ServerCollector collector;
    private final ServerMonitorProperties properties;
    private final Clock clock;
    private final ThreadPoolExecutor worker =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(1),
                    Thread.ofPlatform().daemon().name("server-monitor", 0).factory());
    private final ScheduledExecutorService deadline =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("server-monitor-deadline", 0).factory());
    private final Deque<ResourceTrendPoint> trend = new ArrayDeque<>(MAX_TREND_POINTS);
    private ServerSnapshotVo cached;
    private CompletableFuture<ServerSnapshotVo> inFlight;
    private boolean collecting;
    private Thread collectorThread;
    private Instant nextCollectionAt = Instant.MIN;

    public ServerMonitorService(
            ServerCollector collector, ServerMonitorProperties properties, Clock clock) {
        this.collector = collector;
        this.properties = properties;
        this.clock = clock;
    }

    public synchronized CompletableFuture<ServerSnapshotVo> snapshot() {
        if (cached != null
                && clock.instant().isBefore(cached.sampledAt().plus(properties.cacheTtl())))
            return CompletableFuture.completedFuture(cached);
        if (collecting) return inFlight;
        if (clock.instant().isBefore(nextCollectionAt))
            return CompletableFuture.completedFuture(fallback());
        collecting = true;
        nextCollectionAt = clock.instant().plus(properties.cacheTtl());
        var result = new CompletableFuture<ServerSnapshotVo>();
        inFlight = result;
        var timer =
                deadline.schedule(
                        () -> expire(result),
                        properties.collectionTimeout().toMillis(),
                        TimeUnit.MILLISECONDS);
        try {
            worker.execute(
                    () -> {
                        ServerSnapshotVo sample = null;
                        try {
                            synchronized (this) {
                                collectorThread = Thread.currentThread();
                                if (result.isDone()) return;
                            }
                            sample = collector.collect();
                        } catch (RuntimeException ignored) {
                            // Publish the fallback only after collection state has been cleared.
                        } finally {
                            timer.cancel(false);
                            synchronized (this) {
                                collecting = false;
                                collectorThread = null;
                                // Completion can immediately wake callers or run inline callbacks.
                                // Do not clear state after publishing: a new refresh may have
                                // begun.
                                if (!result.isDone()) {
                                    if (sample != null && !Thread.currentThread().isInterrupted()) {
                                        cached = sample;
                                        recordTrend(sample);
                                        result.complete(sample);
                                    } else result.complete(fallback());
                                }
                            }
                        }
                    });
        } catch (RuntimeException ignored) {
            collecting = false;
            timer.cancel(false);
            result.complete(fallback());
        }
        return result;
    }

    /**
     * Returns the bounded recent (up to 30-minute, max 60-point) host and JVM utilization series.
     */
    public synchronized List<ResourceTrendPoint> recentTrend() {
        pruneTrend(clock.instant());
        return List.copyOf(trend);
    }

    private void recordTrend(ServerSnapshotVo sample) {
        if (sample == null || sample.sampledAt() == null) return;
        Instant sampledAt = sample.sampledAt();
        var host = sample.host();
        var jvm = sample.jvm();
        Double hostCpu = host == null ? null : round1(host.cpuPercent());
        Double hostMem =
                host == null
                                || host.memoryTotalBytes() == null
                                || host.memoryUsedBytes() == null
                                || host.memoryTotalBytes() <= 0
                        ? null
                        : round1(host.memoryUsedBytes() * 100.0 / host.memoryTotalBytes());
        Double jvmCpu = jvm == null ? null : round1(jvm.cpuPercent());
        Double jvmHeap =
                jvm == null || jvm.heapMaxBytes() <= 0 || jvm.heapUsedBytes() < 0
                        ? null
                        : round1(jvm.heapUsedBytes() * 100.0 / jvm.heapMaxBytes());
        var point = new ResourceTrendPoint(sampledAt, hostCpu, hostMem, jvmCpu, jvmHeap);
        ResourceTrendPoint last = trend.peekLast();
        if (last != null && last.sampledAt().equals(sampledAt)) {
            trend.removeLast();
        }
        trend.addLast(point);
        pruneTrend(sampledAt);
    }

    private void pruneTrend(Instant reference) {
        Instant cutoff = reference.minus(TREND_WINDOW);
        while (!trend.isEmpty() && trend.peekFirst().sampledAt().isBefore(cutoff)) {
            trend.removeFirst();
        }
        while (trend.size() > MAX_TREND_POINTS) {
            trend.removeFirst();
        }
    }

    private static Double round1(Double value) {
        if (value == null || !Double.isFinite(value)) return null;
        double clamped = Math.max(0.0, Math.min(100.0, value));
        return Math.round(clamped * 10.0) / 10.0;
    }

    private synchronized void expire(CompletableFuture<ServerSnapshotVo> result) {
        if (inFlight == result && result.complete(fallback()) && collectorThread != null)
            collectorThread.interrupt();
    }

    private synchronized ServerSnapshotVo fallback() {
        return cached == null ? ServerSnapshotVo.unavailable() : cached.asStale("UNAVAILABLE");
    }

    @PreDestroy
    public void close() {
        worker.shutdownNow();
        deadline.shutdownNow();
    }
}

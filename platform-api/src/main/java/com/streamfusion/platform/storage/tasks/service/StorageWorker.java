package com.streamfusion.platform.storage.tasks.service;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.storage.configuration.mapper.StorageInstanceMapper;
import com.streamfusion.platform.storage.maintenance.service.StorageCleanupService;
import com.streamfusion.platform.storage.maintenance.service.StorageHistoryService;
import com.streamfusion.platform.storage.objects.service.StorageFolderService;
import com.streamfusion.platform.storage.s3.StorageRemoteException;
import com.streamfusion.platform.storage.support.StorageJson;
import com.streamfusion.platform.storage.tasks.entity.StorageTask;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import lombok.RequiredArgsConstructor;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Two bounded workers; periodic checks never write probe objects or delete stored files. */
@Component
@RequiredArgsConstructor
public class StorageWorker {
    private final StorageTaskService tasks;
    private final StorageInspectionService inspection;
    private final StorageCleanupService cleanup;
    private final StorageFolderService folders;
    private final StorageInstanceMapper instances;
    private final StorageJson json;
    private final StorageHistoryService history;
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(StorageWorker.class);
    private final Environment environment;
    private final TransactionTemplate transactions;
    private final ThreadPoolExecutor workers =
            new ThreadPoolExecutor(
                    2,
                    2,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(2),
                    runnable -> {
                        var t = new Thread(runnable, "storage-worker");
                        t.setDaemon(true);
                        return t;
                    },
                    new ThreadPoolExecutor.AbortPolicy());
    private long nextClaimWarning;
    private final Semaphore slots = new Semaphore(2);

    private boolean integrationTest() {
        return environment.matchesProfiles("it");
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        if (!integrationTest()) tasks.recover();
    }

    @Scheduled(fixedDelay = 1000)
    public void tick() {
        if (integrationTest() || !slots.tryAcquire()) return;
        StorageTask task = null;
        try {
            task = tasks.claim(UUID.randomUUID().toString());
            if (task == null) {
                slots.release();
                return;
            }
            StorageTask selected = task;
            workers.execute(
                    () -> {
                        try {
                            execute(selected);
                        } finally {
                            slots.release();
                        }
                    });
        } catch (RuntimeException ex) {
            slots.release();
            if (task == null) {
                long now = System.nanoTime();
                if (nextClaimWarning == 0 || now - nextClaimWarning >= 0) {
                    LOG.warn(
                            "Storage task claim failed exceptionType={}",
                            ex.getClass().getSimpleName());
                    nextClaimWarning = now + TimeUnit.MINUTES.toNanos(1);
                }
            } else tasks.finish(task, "FAILED", Map.of("reasonCode", "STORAGE_WORKER_UNAVAILABLE"));
        }
    }

    public void execute(StorageTask task) {
        try (var trace = org.slf4j.MDC.putCloseable("traceId", task.getTraceId());
                var run = org.slf4j.MDC.putCloseable("runId", task.getRunId().toString());
                var taskId = org.slf4j.MDC.putCloseable("taskId", task.getId().toString())) {
            LOG.info(
                    "Storage task started taskId={} runId={} type={}",
                    task.getId(),
                    task.getRunId(),
                    task.getType());
            tasks.validate(task);
            switch (task.getType()) {
                case "CHECK" -> inspection.check(task);
                case "USAGE_SCAN" -> inspection.scan(task);
                case "CLEANUP_PREVIEW" -> cleanup.build(task);
                case "FOLDER_PREVIEW" -> folders.build(task);
                case "FOLDER_DELETE" -> folders.delete(task);
                default -> throw new StorageRemoteException("STORAGE_TASK_TYPE_INVALID", 0);
            }
            LOG.info(
                    "Storage task finished taskId={} runId={} status={}",
                    task.getId(),
                    task.getRunId(),
                    tasks.require(task.getId()).getStatus());
        } catch (RuntimeException ex) {
            String reason =
                    ex instanceof StorageRemoteException remote
                            ? remote.reason()
                            : ex instanceof BusinessException business
                                    ? business.code().name()
                                    : "STORAGE_TASK_FAILED";
            LOG.warn(
                    "Storage task stopped traceId={} taskId={} runId={} reasonCode={} exceptionType={}",
                    task.getTraceId(),
                    task.getId(),
                    task.getRunId(),
                    reason,
                    ex.getClass().getSimpleName());
            transactions.executeWithoutResult(
                    status -> {
                        if (!tasks.lockRunning(task)) return;
                        if (task.getType().startsWith("FOLDER_") && folders.failed(task, ex))
                            return;
                        cleanup.failPreview(task);
                        tasks.finish(
                                task,
                                reason.equals("CANCELLED") ? "CANCELLED" : "FAILED",
                                Map.of(
                                        "reasonCode",
                                        reason,
                                        "suggestion",
                                        "核对接入配置与权限；用traceId、taskId和runId定位日志"));
                    });
        }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void maintenance() {
        if (integrationTest()) return;
        tasks.recover();
        history.prune();
    }

    @Scheduled(fixedDelay = 300000, initialDelay = 15000)
    public void observations() {
        if (integrationTest()) return;
        for (var instance : tasks.dueInstances(instances)) {
            if (json.read(instance.getObservation()).path("checkedAt").asLong() + 300
                    > Instant.now().getEpochSecond()) continue;
            try {
                tasks.enqueue(
                        instance.getId(),
                        "CHECK",
                        instance.getVersion(),
                        UUID.randomUUID().toString(),
                        instance.getCreatedBy(),
                        Map.of("mode", "READ_ONLY", "scopeId", ""),
                        false);
            } catch (RuntimeException ignored) {
                /* Busy/revoked/unavailable remains visible in prior task/observation. */
            }
        }
    }

    @PreDestroy
    public void stop() {
        workers.shutdownNow();
    }
}

package com.streamfusion.platform.algorithm.task.service.impl;

import com.streamfusion.platform.algorithm.task.config.AlgorithmNodeProperties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class TaskReconcileScheduler {
    private final TaskAssignments assignments;
    private final AlgorithmNodeProperties settings;
    private final AtomicLong cursor = new AtomicLong(0);
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Scheduled(fixedDelayString = "${platform.algorithm.reconcile-interval-ms:15000}")
    public void tick() {
        if (!settings.isReconcileEnabled() || !running.compareAndSet(false, true)) {
            return;
        }
        String traceId = UUID.randomUUID().toString().replace("-", "");
        MDC.put("traceId", traceId);
        try {
            long next = assignments.reconcile(cursor.get());
            cursor.set(next);
        } catch (RuntimeException ex) {
            log.warn("Background task reconciliation failed", ex);
        } finally {
            MDC.remove("traceId");
            running.set(false);
        }
    }
}

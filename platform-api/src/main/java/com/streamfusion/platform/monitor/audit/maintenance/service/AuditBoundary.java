package com.streamfusion.platform.monitor.audit.maintenance.service;

import java.time.LocalDateTime;

public record AuditBoundary(LocalDateTime createdAt, Long id) {}

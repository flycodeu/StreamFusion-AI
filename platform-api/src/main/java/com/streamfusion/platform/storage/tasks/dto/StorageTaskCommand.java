package com.streamfusion.platform.storage.tasks.dto;

public record StorageTaskCommand(Long version, Long scopeId, String mode, String idempotencyKey) {}

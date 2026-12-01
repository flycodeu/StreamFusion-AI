package com.streamfusion.platform.storage.tasks;

public record StorageTaskCommand(Long version, Long scopeId, String mode, String idempotencyKey) {}

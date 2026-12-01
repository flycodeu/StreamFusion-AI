package com.streamfusion.platform.storage;

public record StoragePlanExecution(
        Long planVersion, String confirmationToken, String idempotencyKey) {}

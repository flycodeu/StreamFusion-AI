package com.streamfusion.platform.storage.web;

public record StoragePlanExecution(
        Long planVersion, String confirmationToken, String idempotencyKey) {}

package com.streamfusion.platform.storage.objects;

/** Coordinates of an object in a configured storage instance. */
public record StorageObjectLocation(long instanceId, String bucket, String key) {}

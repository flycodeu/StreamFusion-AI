package com.streamfusion.platform.nodes;

/** Published when a node profile/runtime record is deleted so in-memory caches can evict it. */
public record NodeDeletedEvent(String nodeId) {}

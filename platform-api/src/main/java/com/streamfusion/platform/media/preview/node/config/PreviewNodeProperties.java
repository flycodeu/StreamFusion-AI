package com.streamfusion.platform.media.preview.node.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Paths for preview node registration manifests and protected credential storage. */
@ConfigurationProperties(prefix = "platform.preview-node", ignoreUnknownFields = false)
public record PreviewNodeProperties(
        @DefaultValue("") String connectionFile, @DefaultValue("") String credentialDirectory) {}

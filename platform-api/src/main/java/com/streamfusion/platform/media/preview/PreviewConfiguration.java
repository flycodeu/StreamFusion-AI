package com.streamfusion.platform.media.preview;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Enables configuration properties for preview capacity and node scheduling. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
    PreviewProperties.class,
    com.streamfusion.platform.media.preview.node.config.PreviewNodeProperties.class,
    com.streamfusion.platform.media.preview.node.config.OpsPreviewCatalogProperties.class
})
public class PreviewConfiguration {}

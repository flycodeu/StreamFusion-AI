package com.streamfusion.platform.media.runtime.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Enables configuration properties for the local media runtime environment. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaRuntimeProperties.class)
public class MediaRuntimeConfiguration {}

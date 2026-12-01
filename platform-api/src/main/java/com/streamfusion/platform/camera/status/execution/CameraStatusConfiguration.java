package com.streamfusion.platform.camera.status.execution;

import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.status.CameraStatusProperties;
import com.streamfusion.platform.camera.status.probe.CameraPlatformProbe;
import com.streamfusion.platform.camera.status.probe.MediaStatusProbe;
import com.streamfusion.platform.camera.status.probe.RtspDescribeProbe;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CameraStatusConfiguration {
    @Bean(destroyMethod = "close")
    public RtspDescribeProbe cameraStatusProbe(
            CameraNetworkPolicy rules, CameraStatusProperties properties) {
        properties.validate();
        return new RtspDescribeProbe(
                rules,
                new RtspDescribeProbe.Limits(
                        properties.getWorkerThreads(),
                        Math.min(2, properties.getWorkerThreads()),
                        8,
                        16_384,
                        65_536,
                        12_288,
                        16));
    }

    @Bean(destroyMethod = "close")
    public CameraStatusWorker cameraStatusWorker(
            RtspDescribeProbe probe,
            MediaStatusProbe mediaProbe,
            CameraPlatformProbe platformProbe,
            CameraStatusProperties properties) {
        return new CameraStatusWorker(
                probe,
                mediaProbe,
                platformProbe,
                new CameraStatusWorker.Limits(
                        properties.getWorkerThreads(),
                        properties.getQueueCapacity(),
                        Duration.ofMillis(properties.getStartIntervalMs())));
    }
}

package com.streamfusion.platform.algorithm.task.config;

import java.net.URI;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "platform.algorithm.task-preview")
public record TaskPreviewNodes(Map<String, Node> nodes) {
    public TaskPreviewNodes {
        nodes = nodes == null ? Map.of() : Map.copyOf(nodes);
    }

    public record Node(URI baseUri, String token) {
        public Node {
            if (baseUri == null
                    || baseUri.getHost() == null
                    || baseUri.getUserInfo() != null
                    || baseUri.getRawQuery() != null
                    || baseUri.getRawFragment() != null
                    || !java.util.Set.of("", "/").contains(baseUri.getPath())
                    || !("https".equals(baseUri.getScheme())
                            || "http".equals(baseUri.getScheme())
                                    && java.util.Set.of("127.0.0.1", "[::1]", "localhost")
                                            .contains(baseUri.getHost()))
                    || token == null
                    || !token.matches("[!-~]{32,256}"))
                throw new IllegalArgumentException(
                        "Invalid algorithm task preview node configuration");
        }

        @Override
        public String toString() {
            return "TaskPreviewNode[configured]";
        }
    }
}

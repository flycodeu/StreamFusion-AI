package com.streamfusion.platform.nodes;

import jakarta.validation.constraints.*;

public record NodeProfileInput(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}") String nodeId,
        @NotBlank @Size(max = 96) String name,
        @NotBlank @Pattern(regexp = "http|https") String protocol,
        @NotBlank @Size(max = 253) @Pattern(regexp = "[A-Za-z0-9:.\\[\\]-]+") String host,
        @NotNull @Min(1) @Max(65535) Integer port,
        @Min(1) @Max(10000) Integer maxTasks,
        @Pattern(regexp = "ACTIVE|DRAINING|DISABLED") String schedulable,
        Boolean allowCredentialedStream,
        @Size(max = 255) String remark,
        @Pattern(regexp = "[1-9][0-9]{0,17}") String version) {
    @com.fasterxml.jackson.annotation.JsonIgnore
    @AssertTrue(message = "请输入有效的 IP 地址或主机名")
    public boolean isValidHost() {
        return isValidAuthorityHost(host);
    }

    static boolean isValidAuthorityHost(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String candidate =
                value.contains(":") && !value.startsWith("[") ? "[" + value + "]" : value;
        try {
            String parsed =
                    new java.net.URI("http", null, candidate, -1, "/", null, null)
                            .parseServerAuthority()
                            .getHost();
            return parsed != null && !parsed.isBlank();
        } catch (java.net.URISyntaxException invalid) {
            return false;
        }
    }
}

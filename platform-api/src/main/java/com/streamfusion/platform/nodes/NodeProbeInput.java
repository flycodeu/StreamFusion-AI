package com.streamfusion.platform.nodes;

import jakarta.validation.constraints.*;

public record NodeProbeInput(
        @NotBlank @Pattern(regexp = "http|https") String protocol,
        @NotBlank @Size(max = 253) @Pattern(regexp = "[A-Za-z0-9:.\\[\\]-]+") String host,
        @NotNull @Min(1) @Max(65535) Integer port) {
    @com.fasterxml.jackson.annotation.JsonIgnore
    @AssertTrue(message = "请输入有效的 IP 地址或主机名")
    public boolean isValidHost() {
        return NodeProfileInput.isValidAuthorityHost(host);
    }
}

package com.streamfusion.platform.algorithm.task.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record NodeRegistrationDto(
        @Schema(description = "算法节点显示名称") @NotBlank @Size(max = 96) String name,
        @Schema(description = "节点本次启动生成的实例 UUID") @NotNull UUID instanceId,
        @Schema(description = "节点支持的场景编码及对应参数修订号") @NotNull @Size(max = 256)
                Map<
                                @Pattern(regexp = "[a-z][a-z0-9_]{0,63}") String,
                                @NotNull @Pattern(regexp = "standard-1|standard-2|none-1") String>
                        scenarios,
        @Schema(description = "节点支持的任务快照协议版本") @NotNull @Size(max = 8)
                List<@Size(max = 16) String> taskSpecVersions) {}

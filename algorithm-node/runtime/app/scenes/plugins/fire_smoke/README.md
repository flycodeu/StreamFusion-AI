# 烟火识别场景插件 (`fire_detect` / `smoke_detect` / `fire_smoke`)

## 支持场景编码

- `fire_detect`：仅检测火焰（`fire` / `flame`）
- `smoke_detect`：仅检测烟雾（`smoke`）
- `fire_smoke`：同时检测火焰与烟雾

## 判定规则

1. **只执行绑定级区域（`binding.regions`）**：空列表表示全画面，`EXCLUDE` 区域优先于 `INCLUDE`。
2. **模型异常保护**：`inference.status != "OK"` 时返回绑定级 `UNDETERMINED`（`INFERENCE_*`），打断连续计时而不误报。
3. **过小候选门控**：命中 ROI 但最长边小于 `minBoxPx`（默认 `16px`）时判为 `UNDETERMINED`（`TOO_SMALL`）。
4. **区域级稳定性**：按语义类别（`label:fire` / `label:smoke`）作为 `subject_key`，避免火焰边缘抖动重置 `holdSeconds` 计时，同时在告警 `overlays` 中绘制全部合规命中框。

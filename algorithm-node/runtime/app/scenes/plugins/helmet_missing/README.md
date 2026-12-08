# helmet_missing 插件说明

- **支持输入格式**：
  1. 显式类别模型（含 `no_helmet` / `head` 标签）；
  2. 人+帽组合模型（如 `human_safety_multitask_v4_960.onnx` 含 `person`、`helmet` 标签，启用 `SF_RUNTIME_HELMET_INFER_MISSING_FROM_PERSON=true` 时生效）。
- **判定与误报控制**：
  - 严格按 `model_code` 过滤模型输出，避免与同帧其他模型的同名标签混淆。
  - 一顶 `helmet` 最多归属一名人员（头部区域几何得分最高者）。
  - 在判 `VIOLATION` 前先执行三项头部可见性门控：过小（`TOO_SMALL`）、画面顶边裁切（`EDGE_CLIPPED`）、头部被他人重度遮挡（`HEAD_OCCLUDED`）；未通过门控一律输出 `UNDETERMINED`，不计入违规持续时长。
  - 模型执行超时或报错输出 `UNDETERMINED`，同样不累加违规计数。

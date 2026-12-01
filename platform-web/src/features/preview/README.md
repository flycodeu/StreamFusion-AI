# 预览：从页面到播放器

`src/views/preview/Center.vue` 是菜单路由入口，`workspace/PreviewCenterPage.vue` 负责布局、菜单、诊断和全屏。

| 要修改的行为           | 从这里开始                                                          | 状态归属                                                              |
| ---------------------- | ------------------------------------------------------------------- | --------------------------------------------------------------------- |
| 相机目录、搜索和分页   | `catalog/usePreviewCatalog.ts`                                      | 查询结果、分页、取消及设备入口的自动填充回调。                        |
| 打开收藏、按原码流重试 | `workspace/useSavedPreviewWorkspace.ts`                             | 显式打开收藏时取消自动设备入口，确认旧资源释放后恢复格位。            |
| 播放、续租、回收、统计 | `workspace/usePreviewSlots.ts` → `player/player.ts` → `api/api.ts`  | 格位负责播放代次及释放结果，目录和收藏通过格位操作改变播放。          |
| 节点状态和 ZLM 观测    | `nodes/PreviewNodePanel.vue` → `nodes/usePreviewNodeObservation.ts` | 读取模块负责观测结果和刷新，面板按管理权限提供维护、直连及 Ops 导入。 |

账号切换时，页面取消目录和收藏请求，清空目录，通过槽位释放旧账号的播放器。页面销毁时，各自取消读取或释放资源。

在 `platform-web` 运行：

```powershell
pnpm exec vitest run tests/views/PreviewCenterView.test.ts tests/views/PreviewNodePanel.test.ts tests/views/PreviewOpsSync.test.ts src/features/preview/workspace/usePreviewSlots.test.ts
```

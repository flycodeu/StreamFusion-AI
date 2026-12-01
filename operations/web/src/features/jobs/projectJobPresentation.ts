export function jobStatusText(status?: string) {
  return ({
    QUEUED: "排队中",
    RUNNING: "执行中",
    RECOVERING: "恢复中",
    SUCCEEDED: "成功",
    FAILED: "失败",
    UNKNOWN: "结果待核对",
    CANCELLED: "已取消",
  } as Record<string, string>)[status ?? ""] || status || "尚无作业";
}

export function deploymentActionText(action?: string) {
  return ({
    DEPLOY: "发布",
    PUBLISH: "发布",
    VERIFY: "检查现场",
    ROLLBACK: "回退",
    DECOMMISSION: "下线",
  } as Record<string, string>)[action ?? ""] || "部署作业";
}

export const deploymentPhaseLabels: Record<string, string> = {
  QUEUED: "等待执行",
  ARTIFACT_DOWNLOAD: "下载制品",
  TARGET_EXECUTION: "在目标服务器执行",
  OBSERVING: "只读检查现场",
  RECONCILING: "恢复未完成操作",
  BASELINE_RETAINED: "原版本仍在运行",
  VERIFIED: "检查完成",
  DECOMMISSIONED: "已下线",
};

export function deploymentPhaseText(phase?: string) {
  return deploymentPhaseLabels[phase ?? ""] || phase || "";
}

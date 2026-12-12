export const softwareJobLabels: Record<string, string> = {
  QUEUED: "排队中",
  RUNNING: "执行中",
  SUCCEEDED: "已完成",
  FAILED: "执行失败",
  UNKNOWN: "结果未确认",
  CANCELLED: "已取消",
};
export const softwareJobPhaseLabels: Record<string, string> = {
  SERVICE_HOST_TERMINAL: "准备宿主机终端命令",
  APPLICATION_STATE_VERIFIED: "应用状态已核对",
  APPLICATION_CONTROL: "调整应用运行状态",
  APPLICATION_RECONCILE_REQUIRED: "应用操作结果待核对",
  RUNTIME_POLICY: "更新运行策略",
  SOFTWARE_RUNTIME_POLICY_UPDATED: "运行策略已更新",
  RUNTIME_POLICY_UPDATED: "运行策略已更新",
  RUNTIME_POLICY_CLEANUP: "清理软件运行策略",
  SOFTWARE_RESTARTED: "软件已重启",
  SOFTWARE_RELOADED: "配置已重载",
  SOFTWARE_PAUSED: "服务已暂停",
  SOFTWARE_UNPAUSED: "服务已继续",
  SOFTWARE_OPERATION_COMPLETED: "操作已完成",
  HOST_CLIENT_NOT_READY: "宿主机客户端未能运行",
  MANAGEMENT_EXECUTING: "执行管理操作",
  MANAGEMENT_VERIFYING: "核对操作结果",
  MANAGEMENT_EXECUTE: "执行管理操作",
  MANAGEMENT_VERIFY: "核对操作结果",
  MANAGEMENT_COMPLETED: "管理操作已完成",
  MANAGEMENT_RESULT_UNCONFIRMED: "操作结果待核对",
  OPERATION_SUBMITTED: "任务已受理",
  GIT_REPOSITORY_BOUND: "仓库账号已绑定",
  GIT_REPOSITORY_UNBOUND: "仓库账号已解除",
  GIT_REPOSITORY_APPLY: "正在配置仓库账号",
  GIT_PREFLIGHT: "等待仓库配置检查",
  GIT_CONFIGURING: "正在配置仓库账号",
  DOCKER_ACCESS_UPDATED: "Docker 账号权限已更新",
  TRANSFER: "传输安装文件",
  IMPORT: "导入镜像",
  ACTIVATE: "启动服务",
  HEALTH: "检查服务健康",
  RECOVERY: "恢复原版本",
  DOCKER_MATERIAL: "准备 Docker 安装材料",
  DOCKER_PACKAGES_APPLY: "安装 Docker 软件包",
  OFFICIAL_REFRESH: "更新官方软件索引",
  OFFICIAL_PLAN_VERIFY: "复核官方软件包计划",
  INSTALL_RESUMING: "等待继续安装",
  INSTALL_TRANSFER_INTERRUPTED: "网络或材料传输中断",
  OFFICIAL_PACKAGES_APPLY: "安装官方软件包",
  SOFTWARE_PREFLIGHT: "检查软件安装条件",
  SOFTWARE_REJECTED: "安装已停止",
  SERVICE_CONFIGURE: "写入服务配置",
  SERVICE_HEALTH: "检查服务健康",
  CONFIGURATION_STOP: "停止服务以应用配置",
  CONFIGURATION_CREATE: "应用服务配置",
  SERVICE_INSTALLED: "软件已安装",
  SERVICE_NOT_CREATED: "服务尚未创建",
  SERVICE_HEALTH_FAILED: "服务健康检查未通过",
  SERVICE_NOT_STARTED: "安装未开始",
  SERVICE_RECONCILE_REQUIRED: "安装结果待核对",
  NATIVE_RECONCILE_REQUIRED: "安装结果待核对",
  OFFICIAL_PLAN_CHANGED: "安装计划已变化",
  OFFICIAL_PREPARATION_INTERRUPTED: "安装准备已中断",
  OFFICIAL_REFRESH_FAILED: "软件源刷新失败",
  INSTALL_QUEUE_EXPIRED: "排队已超时",
  NODE_INSTALL: "安装 Node.js",
  NODE_CHANGE: "更新 Node 环境",
  NODE_ENVIRONMENT_UPDATED: "Node 环境已更新",
  SOFTWARE_UNINSTALL: "卸载软件",
  SOFTWARE_UNINSTALLED: "软件已卸载",
  SOFTWARE_UNINSTALLING: "正在卸载软件",
  PREFLIGHT: "等待执行",
  TARGET_EXECUTION: "目标执行中",
  SERVICE_IMAGE_PULL: "拉取固定镜像",
  SERVICE_IMAGE_TRANSFER: "接收离线镜像",
  INSTALL_MATERIAL_DOCKER: "接收并校验离线镜像",
  INSTALL_MATERIAL_NATIVE: "准备安装材料",
  SERVICE_IMAGE_LOAD: "导入离线镜像",
  SERVICE_IMAGE_VERIFY: "校验镜像身份",
  SERVICE_CREATE: "创建服务实例",
  SERVICE_INITIALIZING: "启动与初始化",
  SERVICE_READY: "服务检查通过",
  NATIVE_MATERIAL: "校验与准备原生材料",
  NATIVE_DOWNLOAD: "下载原生安装文件",
  NATIVE_VERIFY: "校验安装文件",
  COMMAND_ARTIFACT_TRANSFER: "接收自定义安装包",
  COMMAND_INSTALL: "执行安装命令",
  COMMAND_VERIFY: "验证安装结果",
  MANAGEMENT_ROLLBACK: "恢复原配置",
  OPERATION_RESTORED: "配置未生效，已恢复原配置",
  MANAGEMENT_REBIND: "核对更新后的服务配置",
  COMMAND_UNINSTALL: "执行卸载命令",
  COMMAND_DELETE_DATA: "删除软件数据",
  NATIVE_FFMPEG_CONFIGURE: "检查 FFmpeg 构建配置",
  NATIVE_FFMPEG_BUILD: "编译 FFmpeg",
  NATIVE_PYTHON_CONFIGURE: "检查 Python 构建配置",
  NATIVE_PYTHON_BUILD: "编译 Python",
  NATIVE_PYTHON_INSTALL: "安装独立 Python 环境",
  NATIVE_REDIS_BUILD: "编译 Redis",
  NATIVE_NGINX_CONFIGURE: "检查 Nginx 构建配置",
  NATIVE_NGINX_BUILD: "编译 Nginx",
  NATIVE_ZLM_CONFIGURE: "检查 ZLM 构建配置",
  NATIVE_ZLM_BUILD: "编译 ZLM",
  NATIVE_START: "启动原生服务",
  NATIVE_NOT_STARTED: "原生安装未开始",
  SOFTWARE_PENDING: "等待软件执行",
  SOFTWARE_ADOPTED: "生命周期已接管",
  SOFTWARE_UNMANAGED: "已解除管理",
  SOFTWARE_STATE_VERIFIED: "软件状态已核对",
  SOFTWARE_RECONCILE_REQUIRED: "需要核对软件状态",
  CANCELLED: "已取消",
};

export interface InstallTransferStatus {
  receivedBytes: number;
  totalBytes: number;
  observedAt: string;
  lastChangeAt: string;
}

export function installTransferPresentation(progress: InstallTransferStatus, now: number) {
  const { receivedBytes, totalBytes, observedAt, lastChangeAt } = progress;
  const percentage = Math.floor(receivedBytes / totalBytes * 1000) / 10;
  if (now - Date.parse(observedAt) >= 15000) {
    return { percentage, message: "暂未收到新的目标进度，显示最后一次观测。" };
  }
  if (receivedBytes === totalBytes) {
    return { percentage, message: "文件字节已到齐，正在校验材料。" };
  }
  if (now - Date.parse(lastChangeAt) >= 30000) {
    return { percentage, message: "目标仍可查询，已接收大小超过 30 秒未变化。" };
  }
  return { percentage, message: "" };
}

export function softwareJobStatusLabel(status?: string) {
  return softwareJobLabels[status || ""] || "状态待确认";
}

export function softwareJobPhaseLabel(phase?: string) {
  return softwareJobPhaseLabels[phase || ""] || "阶段待确认";
}
export function softwareJobDiagnostic(status?: string, phase?: string, phases = softwareJobPhaseLabels) {
  const state = status
    ? softwareJobLabels[status] || "状态未识别"
    : "状态未提供";
  const stage = phase
    ? phases[phase] || "阶段未识别"
    : "阶段未提供";
  return `${state} · ${stage}`;
}

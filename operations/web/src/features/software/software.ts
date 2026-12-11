import type { ObservationAttempt } from "../observation/observation";
import type { RuntimePolicyState } from "./runtime/runtimePolicy";
import type {
  InstallationPaths,
  OfficialInstallation,
  ServiceConfiguration,
  ServiceRecipe,
} from "../service-installation/serviceInstallation";
export type SoftwareType =
  | "GIT"
  | "NODE"
  | "JAVA"
  | "DOCKER"
  | "MAVEN"
  | "MINIO"
  | "CODEX"
  | "CLAUDE"
  | "MEDIAMTX"
  | "MYSQL"
  | "REDIS"
  | "ZLM"
  | "PYTHON"
  | "FFMPEG"
  | "NGINX"
  | "JENKINS"
  | "SEAWEEDFS"
  | "LABEL_STUDIO"
  | "OTHER";
export type SoftwareRuntime = "SYSTEMD" | "DOCKER" | "TOOL";
export type SoftwareAction = "START" | "STOP" | "RESTART" | "RELOAD" | "PAUSE" | "UNPAUSE";

export interface SoftwareMetadata {
  versionSource?: string;
  versionStatus?: string;
  packageName?: string;
  executablePath?: string;
  serviceFile?: string;
  listeningPorts?: string[];
  containerName?: string;
  dockerRootDir?: string;
  mounts?: { source?: string; destination: string; volume?: string; readOnly: boolean }[];
  portMappings?: string[];
  logSource?: string;
  logPath?: string;
  locationStatus?: "AVAILABLE" | "UNAVAILABLE";
}

export interface SoftwareInstance {
  configurationAvailable?: boolean;
  id: string;
  name: string;
  hostId: string;
  hostName: string;
  softwareType: SoftwareType;
  softwareVersion: string;
  runtimeKind: SoftwareRuntime;
  locator: string;
  managementMode: "OBSERVE" | "MANAGED" | "RELEASED";
  desiredState: "UNCHANGED" | "RUNNING" | "STOPPED" | "INSTALLED" | "REMOVED" | "PAUSED";
  actualState:
    "UNKNOWN" | "RUNNING" | "STOPPED" | "INSTALLED" | "MISSING" | "FAILED" | "REMOVED" | "PAUSED";
  observation?: SoftwareMetadata & {
    locator?: string;
    runtimePolicy?: RuntimePolicyState;
    state: SoftwareInstance["actualState"];
    identityHash: string;
    version: string;
    observedAt: string;
    errorCode: string;
    message: string;
    source: string;
  };
  latestAttempt?: ObservationAttempt;
  observationRevision?: number;
  freshness: "UNOBSERVED" | "FRESH" | "STALE";
  version: string;
  lastJobId: string;
  errorCode: string;
  dataOwnership: string;
  createdAt: string;
  updatedAt: string;
  installationStatus?:
    "" | "INSTALLING" | "READY" | "FAILED" | "UNKNOWN" | "CANCELLED" | "UNINSTALLED";
  installationJobId?: string;
  nodeEnvironmentId?: string;
  nodeDataPaths?: string[];
  installationPaths?: InstallationPaths;
  installationEvidence?: {
    observedVersion: string;
    observedAt: string;
    health: string;
    containerId: string;
    binaryPath?: string;
  };
  installation?: {
    source?: {type:string;sha256?:string;byteSize?:number};
    definition?: ServiceRecipe;
    config?: ServiceConfiguration;
    official?: OfficialInstallation;
  };
}

export interface SoftwareJob {
  id: string;
  status: string;
  phase: string;
  errorCode: string;
  traceId: string;
  updatedAt: string;
  targetAckPending: boolean;
}

export function softwareHasInstallationRecord(item: SoftwareInstance): boolean {
  return !!(item.installationJobId && item.installation?.definition && item.installation.config);
}

export function softwareIsHistoryOnly(item: SoftwareInstance): boolean {
  return item.locator === `pending:${item.id}` && item.managementMode !== "MANAGED" &&
    (item.installationStatus === "FAILED" || item.installationStatus === "CANCELLED");
}

export interface SoftwareMutationResult {
  softwareInstanceId: string;
  jobId?: string;
}

export interface SoftwareRegistrationDraft {
  name: string;
  hostId: string;
  softwareType: SoftwareType;
  runtimeKind: SoftwareRuntime;
  locator: string;
  softwareVersion: string;
}

export interface SoftwareDiscoveryCandidate extends SoftwareMetadata {
  name: string;
  softwareType: SoftwareType;
  runtimeKind: SoftwareRuntime;
  locator: string;
  state: SoftwareInstance["actualState"];
  version: string;
  ports: string[];
  configPaths: string[];
  registeredId?: string;
}

export interface SoftwareDiscoveryReport {
  hostId: string;
  hostVersion: string;
  observedAt: string;
  limited: boolean;
  candidates: SoftwareDiscoveryCandidate[];
  checks: {
    source: "SYSTEMD" | "DOCKER" | "TOOLS" | "CONFIG";
    status: "AVAILABLE" | "UNAVAILABLE";
    code: string;
  }[];
  configurations: {
    softwareType: SoftwareType;
    path: string;
    port?: number;
    bindAddress?: string;
  }[];
}

export const softwareTypes: Record<SoftwareType, string> = {
  GIT: "Git",
  NODE: "Node.js",
  DOCKER: "Docker Engine",
  JAVA: "Java",
  MAVEN: "Maven",
  MINIO: "MinIO",
  CODEX: "Codex CLI",
  CLAUDE: "Claude Code",
  MEDIAMTX: "MediaMTX",
  MYSQL: "MySQL",
  REDIS: "Redis",
  ZLM: "ZLMediaKit",
  PYTHON: "Python",
  FFMPEG: "FFmpeg",
  NGINX: "Nginx",
  JENKINS: "Jenkins",
  SEAWEEDFS: "SeaweedFS",
  LABEL_STUDIO: "Label Studio",
  OTHER: "其他服务",
};
export function softwareTypeLabel(item: SoftwareInstance) {
  const definition = item.installation?.definition;
  return definition?.commands && !definition.commands.builtin ? definition.name : softwareTypes[item.softwareType] || definition?.name || "其他软件";
}
export const softwareModes = {
  OBSERVE: "只读登记",
  MANAGED: "已接管",
  RELEASED: "已解除",
};
export const softwareRuntimeLabels: Record<SoftwareRuntime, string> = {
  SYSTEMD: "systemd 服务",
  DOCKER: "Docker 容器",
  TOOL: "程序工具",
};

export function softwareVersionLabel(
  metadata?: SoftwareMetadata,
  runtime?: SoftwareRuntime,
) {
  if (metadata?.versionSource === "TEMPLATE" || metadata?.versionStatus === "DECLARED") return "配置版本";
  if (metadata?.versionSource === "PACKAGE") return "安装包版本";
  if (metadata?.versionSource === "IMAGE_REFERENCE" || runtime === "DOCKER")
    return "镜像引用";
  return "程序版本";
}

export function softwareVersionReason(
  metadata?: SoftwareMetadata,
  runtime?: SoftwareRuntime,
) {
  if (metadata?.versionSource === "TEMPLATE" || metadata?.versionStatus === "DECLARED") return "来自安装配置";
  if (metadata?.versionStatus === "METADATA_UNAVAILABLE")
    return "版本信息不可读取";
  if (metadata?.versionStatus === "METADATA_LIMIT") return "本次未探测版本";
  if (
    runtime === "SYSTEMD" &&
    metadata?.versionStatus === "NO_PACKAGE_EVIDENCE"
  )
    return "未找到关联的软件包";
  if (runtime === "SYSTEMD") return "尚未采集版本";
  return "尚未识别";
}

export function cleanObservedVersionText(value?: string) {
  if (!value) return "";
  const trimmed = value.trim();
  if (!trimmed) return "";
  if (
    /Failed to load native library:jansi|UnsatisfiedLinkError/i.test(trimmed) &&
    trimmed.includes("Apache Maven ")
  ) {
    return trimmed.slice(trimmed.indexOf("Apache Maven ")).trim();
  }
  const filtered = trimmed
    .split(/\r?\n/)
    .filter(
      (line) =>
        !/Failed to load native library:jansi|libjansi\.so|java\.lang\.UnsatisfiedLinkError.*jansi/i.test(
          line,
        ),
    )
    .join("\n")
    .trim();
  return filtered || trimmed;
}

export function softwareVersionText(value?: string) {
  const cleaned = cleanObservedVersionText(value);
  if (!cleaned) return "";
  return (
    cleaned.match(/(?:openjdk version|java version)\s+"([^"]+)"/)?.[1] ||
    cleaned.match(/Apache Maven\s+([0-9][^\s(]*)/)?.[1] ||
    cleaned.match(/^(?:Python|ffmpeg version)\s+(\S+)/)?.[1] ||
    cleaned
  );
}

export function softwareVersionWithoutDigest(value?: string) {
  if (!value || /^(?:image:|\S+@)?sha256:[a-f0-9]{12,64}$/i.test(value.trim())) return "";
  return value;
}

export function softwareVersionSummary(item: SoftwareInstance) {
  const observation = item.observation;
  const value = softwareVersionText(softwareVersionWithoutDigest(observation?.version));
  if (
    observation?.versionSource === "IMAGE_REFERENCE" ||
    observation?.versionStatus === "IMAGE_ONLY" ||
    (observation?.version && !value) ||
    (item.runtimeKind === "DOCKER" && !observation?.versionSource && observation?.versionStatus !== "VERIFIED")
  ) {
    return { label: "程序版本", value: "版本未确认" };
  }
  return {
    label: softwareVersionLabel(observation),
    value: value || softwareVersionReason(observation, item.runtimeKind),
  };
}
export const softwareDesiredLabels = {
  PAUSED: "暂停",
  REMOVED: "已卸载",
  UNCHANGED: "保持现状",
  INSTALLED: "已安装（按需使用）",
  RUNNING: "运行",
  STOPPED: "停止",
};
export const softwareActualLabels = {
  PAUSED: "已暂停",
  REMOVED: "已卸载",
  UNKNOWN: "未确认",
  RUNNING: "运行中",
  STOPPED: "已停止",
  INSTALLED: "已安装",
  MISSING: "未找到",
  FAILED: "运行异常",
};
export const softwareJobErrorMessages: Record<string, string> = {
  NATIVE_DOWNLOAD_INTERRUPTED: "下载中断，尚未安装软件包。可重新安装，Docker 会校验并复用已下载的文件。",
  DOCKER_PACKAGE_APPLY_FAILED: "APT 安装失败，Docker 软件包尚未安装。查看作业日志后可重新安装。",
  TERMINAL_TOOLS_PLATFORM: "无法确认宿主机系统，请检查 /etc/os-release 中的发行版和版本。",
  TERMINAL_TOOLS_LAUNCHER: "无法安装 sf-docker，请检查 /usr/local/bin 的所有者、权限和同名文件。",
  TERMINAL_TOOLS_DPKG: "请在主机运行 sudo dpkg --audit，处理未完成的软件包操作后重试。",
  TERMINAL_TOOLS_APT_UPDATE: "无法更新客户端的软件包索引。请在主机运行 sudo apt-get update，检查软件源和网络。",
  TERMINAL_TOOLS_APT_PLAN: "无法从主机的 APT 软件源补齐客户端，请检查软件包版本及依赖。",
  TERMINAL_TOOLS_APT_INSTALL: "客户端软件包安装失败，请检查主机的 APT 锁、磁盘空间和软件源。",
  TERMINAL_TOOLS_VERIFY: "宿主机命令检查失败。请分别运行 mysql、redis-cli、psql 和 curl 的 --version 命令。",
  TERMINAL_TOOLS_INSTALL_FAILED: "宿主机终端工具准备失败，请打开安装日志查看原因。",
  HOST_CLIENT_NOT_READY: "客户端未能运行，请查看作业日志，再到主机详情的「终端工具维护」修复。",
  CONFIG_FILE_CHANGED: "配置已被修改，请重新读取并检查。",
  CONFIG_FILE_INVALID: "配置检查未通过，请修正后重试。",
  CONFIG_FILE_UNSUPPORTED: "此配置超出当前文件编辑范围，请使用配置模板维护。",
  CONFIG_FILE_UNSAFE: "配置路径或文件权限异常，请先核对服务器文件。",
  CONFIG_FILE_UNREADABLE: "配置文件无法读取，请检查目录和读取权限。",
  CONFIG_FILE_PYTHON_REQUIRED: "配置文件编辑需要服务器已有 Python 3.9 或更新版本。",
  CONFIG_FILE_CONTENT_INVALID: "配置内容未通过核对，请重新读取并检查。",
  CONFIG_FILE_RELOAD_FAILED: "Nginx 未确认加载新配置，请查看原任务的恢复结果。",
  CONFIG_FILE_STATE_CHANGED: "服务状态已变化，请重新读取并检查。",
  CONFIG_FILE_COMMAND_FAILED: "配置检查或服务操作未完成，请核对原任务。",
  CONFIG_FILE_RESULT_UNCONFIRMED: "配置结果尚未确认，请核对原任务。",
  CONFIG_FILE_APPLY_RESTORED: "本次配置未生效，已恢复原配置。",
  CONFIG_FILE_ROLLBACK_UNCONFIRMED: "原配置恢复结果尚未确认，请核对原任务。",
  CONFIG_FILE_LIMIT: "配置文件或检查输出超过大小限制，请精简后重试。",
  SERVICE_IMAGE_INSPECT_FAILED: "无法读取目标主机上的固定镜像，请检查 Docker 状态和镜像是否已拉取或导入。",
  SERVICE_IMAGE_PLATFORM_MISMATCH: "镜像平台与安装方案不符，请选择匹配目标主机架构的安装材料。",
  SERVICE_IMAGE_IDENTITY_MISMATCH: "镜像摘要未通过核对，请检查安装方案的固定镜像和目标主机上的实际镜像。",
  RUNTIME_POLICY_INVALID: "请检查当前运行方式支持的策略和停止等待时间。",
  RUNTIME_POLICY_UNSUPPORTED: "当前服务不支持所选策略，请重新读取后调整。",
  RUNTIME_POLICY_READ_FAILED: "运行策略读取失败，请检查服务配置与读取权限后重试。",
  RUNTIME_POLICY_DOCKER_BOOT_DISABLED: "主机 Docker 尚未设置开机启动，请先核对 Docker Engine 的运行策略。",
  RUNTIME_POLICY_HELD_CONFIGURATION: "软件已保持停止，请先启动后再修改运行配置。",
  RUNTIME_POLICY_STOP_TIMEOUT_IMMUTABLE: "现有容器的停止等待时间不能直接修改，请保留当前值。",
  RUNTIME_POLICY_UNCONFIRMED: "运行策略结果尚未确认，请核对原操作。",
  RUNTIME_POLICY_STATE_MISMATCH: "实际运行状态与本次操作不一致，请核对原操作。",
  RUNTIME_POLICY_STOP_UNCONFIRMED: "尚未确认软件已保持停止，请核对原操作。",
  RUNTIME_POLICY_RECORD_DAMAGED: "保存的运行策略不可读取，请核对服务器上的策略文件。",
  RUNTIME_POLICY_BINDING_CONFLICT: "服务身份在配置期间发生变化，请核对原操作。",
  RUNTIME_POLICY_CLEANUP_UNCONFIRMED: "软件已卸载，运行策略清理结果待核对，请打开原操作。",
  NODE_REGISTRY_CHANGED: "镜像列表或账号配置已变化，请重新预检并确认。",
  NODE_REGISTRY_RESULT_MISMATCH: "账号镜像回读与所选地址不一致，请核对原作业。",
  NODE_REGISTRY_NPM_REQUIRED: "请先在此环境安装带有 npm 的 Node 版本。",
  NODE_REGISTRY_PATH_UNSAFE: "请检查 .npmrc 的文件归属、权限和链接。",
  NODE_REGISTRY_READ_FAILED: "npm 配置不可读，请检查 .npmrc 和 npm 程序。",
  NODE_REGISTRY_CONFIG_UNSUPPORTED: "registry 包含变量或认证地址，请在服务器核对 .npmrc。",
  NODE_REGISTRY_CONFIG_REJECTED: "npm 拒绝此配置，原文件未替换；请检查配置格式。",
  NODE_REGISTRY_OTHER_CONFIG_CHANGED: "新配置改变了其他设置，原文件未替换；请核对 .npmrc。",
  NODE_REGISTRY_RESULT_UNCONFIRMED: "镜像切换结果待确认，请核对原作业。",
  DOCKER_CONTAINER_DEPENDENCIES_UNCONFIRMED: "Docker Engine 当前不可访问，无法确认容器依赖。请检查 Engine 状态；若已停止，请先明确启动 Docker，再提交卸载。启动可能恢复原有容器，请先确认业务影响。",
};
// Protocol codes remain available in diagnostics, not as normal page copy.
export function softwareObservationMessage(message?: string, errorCode?: string) {
  if (errorCode) return "检查未完成，请查看诊断信息";
  if (!message || ["READY", "SERVICE_INSTALLED", "SOFTWARE_STATE_VERIFIED"].includes(message)) return "";
  return /^[A-Z][A-Z0-9_]+$/.test(message) ? "检查结果待确认" : message;
}

export function softwareInstallationReady(item: SoftwareInstance) {
  return !item.installationStatus || item.installationStatus === "READY";
}

export function softwareUninstallAvailable(item: SoftwareInstance) {
  return item.managementMode === "MANAGED" && !!item.installation &&
    !["INSTALLING", "UNKNOWN", "UNINSTALLED"].includes(item.installationStatus || "");
}

export function softwareIsDockerEngine(item: SoftwareInstance) {
  return item.softwareType === "DOCKER" || item.installation?.definition?.key === "docker" ||
    (item.runtimeKind === "SYSTEMD" && item.locator === "docker.service");
}

export function softwareIsTool(item: SoftwareInstance) {
  return (
    item.runtimeKind === "TOOL" ||
    item.installation?.definition?.kind === "TOOL"
  );
}

export function softwareLifecycleAvailable(item: SoftwareInstance) {
  return (
    softwareInstallationReady(item) ||
    (item.installationStatus === "FAILED" &&
      item.managementMode === "MANAGED" &&
      (item.runtimeKind === "DOCKER"
        ? /^[a-f0-9]{64}$/.test(item.locator)
        : !!item.locator && !item.locator.startsWith("pending:")) &&
      /^[a-f0-9]{64}$/.test(item.observation?.identityHash || ""))
  );
}

export function softwareState(item: SoftwareInstance) {
  if (item.installationStatus === "UNINSTALLED" || item.actualState === "REMOVED")
    return { label: "已卸载", tone: "state-muted" };
  if (item.managementMode === "RELEASED")
    return { label: "已解除", tone: "state-muted" };
  if (!softwareInstallationReady(item)) {
    const labels = {
      INSTALLING: "安装中",
      FAILED: "安装失败",
      UNKNOWN: "安装待核对",
      CANCELLED: "安装已取消",
    };
    return {
      label:
        labels[item.installationStatus as keyof typeof labels] || "安装未确认",
      tone:
        item.installationStatus === "FAILED" ? "state-error" : "state-muted",
    };
  }
  if (
    item.latestAttempt?.code &&
    !["READY", "NOT_CHECKED"].includes(item.latestAttempt.code)
  )
    return item.observation?.observedAt
      ? {
          label: `上次${softwareActualLabels[item.observation.state] || "未知"}`,
          tone: "state-muted",
        }
      : { label: "待检查", tone: "state-muted" };
  if (item.freshness === "UNOBSERVED")
    return { label: "未检查", tone: "state-muted" };
  if (item.freshness === "STALE")
    return {
      label: `上次${softwareActualLabels[item.observation?.state || item.actualState] || "未知"}`,
      tone: "state-muted",
    };
  return {
    label: softwareActualLabels[item.actualState] || "未确认",
    tone: ["RUNNING", "INSTALLED"].includes(item.actualState)
      ? "state-success"
      : ["MISSING", "FAILED"].includes(item.actualState)
        ? "state-error"
        : "state-muted",
  };
}

import type { SoftwareJob } from "../software/software";

export interface PageResult<T> { items: T[]; nextCursor: string }
export interface JobSummary extends SoftwareJob {
  kind: string;
  targetId: string;
  instanceId?: string;
  softwareInstanceId?: string;
  subjectName?: string;
  hostName?: string;
  operationKey?: string;
  createdAt: string;
}

export const jobKindLabels: Record<string, string> = {
  PROJECT_DEPLOY: "发布项目", PROJECT_VERIFY: "检查项目服务", PROJECT_ROLLBACK: "回退项目",
  SOFTWARE_RUNTIME_POLICY: "修改运行策略", APP_RUNTIME_POLICY: "应用运行策略",
  APP_START: "启动应用", APP_STOP: "停止应用", APP_RESTART: "重启应用",
  SOFTWARE_INSTALL: "软件安装", SOFTWARE_CONFIGURE: "软件配置", SOFTWARE_UNINSTALL: "软件卸载",
  SOFTWARE_START: "启动服务", SOFTWARE_STOP: "停止服务", SOFTWARE_RESTART: "重启服务",
  SOFTWARE_RELOAD: "重载配置", SOFTWARE_PAUSE: "暂停服务", SOFTWARE_UNPAUSE: "继续服务",
  SOFTWARE_ADOPT: "接管软件", SOFTWARE_UNMANAGE: "解除管理", SOFTWARE_OPERATION: "软件操作",
  SOFTWARE_DOCKER_ACCESS: "Docker 账号权限", NODE_ENVIRONMENT_CHANGE: "Node.js 环境配置",
  GIT_REPOSITORY_CHANGE: "Git 仓库操作", GIT_ACCOUNT_CHANGE: "Git 账号配置",
  PLUGIN_INSTALL: "工具安装", PLUGIN_REMOVE: "工具卸载",
};
export function jobKindLabel(kind: string) { return jobKindLabels[kind] || "软件操作"; }

export function isProjectJob(kind?: string) {
  return kind === "PROJECT_DEPLOY" || kind === "PROJECT_VERIFY" || kind === "PROJECT_ROLLBACK";
}

export interface LogSelection { jobId?: string; softwareId?: string; title?: string }

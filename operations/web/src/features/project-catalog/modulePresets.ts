import { deployModeText } from "../../applicationProjects";

export const pipelineKinds = {
  BACKEND: "后端 · Java / Maven",
  FRONTEND: "前端 · Node.js",
  ALGORITHM: "算法 · Python",
  OTHER: "其他（无内置流水线）",
};
export const environmentPresets = [
  "JDK 21、Spring Boot、Maven",
  "JDK 17、Spring Boot、Maven",
  "Node.js 24、pnpm、Vue、Vite",
  "Node.js 22、npm、React",
  "Python 3.12、uv",
];
export const dependencyPresets = [
  "MySQL",
  "Redis",
  "Nginx",
  "SeaweedFS",
  "Java 21",
  "Maven",
  "Node.js",
  "Python",
  "uv",
  "Docker",
  "FFmpeg",
  "ZLMediaKit",
  "MediaMTX",
];
export const profilePresets = ["dev", "test", "stage", "prod"];
export const runtimeModePresets = [
  { label: "原生 systemd 进程", value: "NATIVE" },
  { label: "Docker 容器", value: "DOCKER" },
  { label: "Nginx 静态站点", value: "STATIC" },
];
export function runtimeModeText(mode?: string) {
  return deployModeText(mode);
}

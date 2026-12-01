import type { ModuleVariable, ProjectServiceRegistration } from "../../project-catalog/applicationProjects";
import type { EnvironmentFormVariable, EnvironmentFormProxyRule } from "../environmentPatch";

export interface EditableConfigFile {
  filename: string;
  content: string;
  baseline: string;
  existsOnServer: boolean;
  loading?: boolean;
  saved?: boolean;
}

export function toEditableVars(vars?: ModuleVariable[]): EnvironmentFormVariable[] {
  return (vars || []).map((v) => ({
    name: v.name,
    mode: v.credentialId ? "CREDENTIAL" : "PLAIN",
    value: v.value || "",
    credentialRef: v.credentialId
      ? `${v.credentialId}:${v.credentialRevision || "1"}`
      : "",
  }));
}

export function defaultConfigFilename(kind: string | undefined, envName: string, prof: string, mode: string) {
  if (mode === "STATIC" || kind === "FRONTEND") {
    return `.env.${(envName || "production").trim()}`;
  }
  if (kind === "BACKEND") {
    const p = (prof || envName || "test").trim();
    return p ? `application-${p}.yml` : "application.yml";
  }
  return "config.yaml";
}

export function initialConfigFiles(
  registration: ProjectServiceRegistration | undefined,
  defaultFilename: string,
): EditableConfigFile[] {
  const map = new Map<string, EditableConfigFile>();
  const existing = registration?.configFiles || [];
  for (const meta of existing) {
    if (!validConfigFilename(meta.filename)) continue;
    map.set(meta.filename, {
      filename: meta.filename,
      content: "",
      baseline: "",
      existsOnServer: true,
    });
  }
  for (const file of registration?.configDrafts || []) {
    const old = map.get(file.filename);
    map.set(file.filename, {
      filename: file.filename,
      content: file.content,
      baseline: file.content,
      existsOnServer: old?.existsOnServer || false,
      saved: true,
    });
  }
  if (!map.size) {
    map.set(defaultFilename, {
      filename: defaultFilename,
      content: "",
      baseline: "",
      existsOnServer: false,
    });
  }
  return Array.from(map.values());
}

export function sanitizeSiteName(raw: string) {
  return raw
    .toLowerCase()
    .replace(/[^a-z0-9._-]+/g, "-")
    .replace(/^-+|-+$/g, "")
    .slice(0, 60);
}

export function platformApiRule(moduleId: string): EnvironmentFormProxyRule {
  return { location: "/api", targetType: "MODULE", targetModuleId: moduleId, upstreamUrl: "",
    stripPrefix: true, webSocket: false, sse: false };
}

export function validConfigFilename(filename: string) {
  return /^[A-Za-z0-9][A-Za-z0-9._-]{0,74}\.(?:yml|yaml|properties)$/.test(filename) && !filename.includes("..");
}

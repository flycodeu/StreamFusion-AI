import { request } from "../../lib/http/api";
import type { moduleEdit, ApplicationProject } from "./applicationProjects";

export interface RepositoryEdit {
  id: string;
  name: string;
  url: string;
  branch: string;
  jenkinsCredentialId?: string;
}

export async function saveModuleCatalog(
  project: ApplicationProject,
  modules: ReturnType<typeof moduleEdit>[],
  repositories?: RepositoryEdit[],
) {
  const saved = await request<ApplicationProject>(
    `/application-projects/${project.id}/catalog`,
    "PATCH",
    { version: project.version, modules, repositories },
  );
  const added = saved.modules.find(
    (item) => !project.modules.some((previous) => previous.id === item.id),
  );
  return { project: saved, moduleId: modules[0]?.id || added?.id || undefined };
}

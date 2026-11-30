import type { ApplicationProject } from "../../applicationProjects";

export type CatalogSaved = (
  project: ApplicationProject,
  navigation: number,
  moduleId?: string,
  created?: boolean,
) => void | Promise<void>;

export type DescribeCatalogError = (error: unknown, fallback: string) => string;

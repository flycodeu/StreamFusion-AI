import { onScopeDispose, ref, shallowRef, type Ref } from "vue";
import {
  moduleEdit,
  newModuleDraft,
  repositoryId,
  type ApplicationProject,
  type InspectedModule,
  type ModuleKind,
  type ProjectModule,
} from "../../applicationProjects";
import type { CatalogSaved, DescribeCatalogError } from "./catalogTypes";
import { saveModuleCatalog, type RepositoryEdit } from "./saveModuleCatalog";

const separateRepository = "new-repository";

function applySuggestion(
  draft: ReturnType<typeof newModuleDraft>,
  existing: ProjectModule,
  suggestion: InspectedModule,
) {
  if (!existing.catalog) draft.kind = suggestion.kind;
  draft.environment ||= suggestion.environment;
  draft.startCommand ||= suggestion.startCommand;
  if (!draft.runtimeMode && suggestion.recommendedRuntimeMode)
    draft.runtimeMode = suggestion.recommendedRuntimeMode;
  if (!draft.dependencies?.length && suggestion.dependencies?.length)
    draft.dependencies = [...suggestion.dependencies];
  if (!draft.buildCommand && suggestion.buildCommand)
    draft.buildCommand = suggestion.buildCommand;
  if (!draft.testCommand && suggestion.testCommand)
    draft.testCommand = suggestion.testCommand;
  if (!draft.artifactPath && suggestion.artifactPath)
    draft.artifactPath = suggestion.artifactPath;
  if (!draft.defaultPort && suggestion.defaultPort)
    draft.defaultPort = suggestion.defaultPort;
  if (!draft.healthPath && suggestion.healthPath)
    draft.healthPath = suggestion.healthPath;
  if (!draft.profiles?.length && suggestion.profiles?.length)
    draft.profiles = [...suggestion.profiles];
  if (!draft.defaultProfile && suggestion.defaultProfile)
    draft.defaultProfile = suggestion.defaultProfile;
  if (!draft.envHints?.length && suggestion.envHints?.length)
    draft.envHints = [...suggestion.envHints];
  if (!draft.proxyHints?.length && suggestion.proxyHints?.length)
    draft.proxyHints = [...suggestion.proxyHints];
  if (!draft.configTemplates?.length && suggestion.configTemplates?.length)
    draft.configTemplates = suggestion.configTemplates.map((item) => ({
      ...item,
    }));
  if (!draft.supportsContainer && suggestion.supportsContainer)
    draft.supportsContainer = true;
}

export function useModuleEditor(
  project: Ref<ApplicationProject | undefined>,
  navigation: () => number,
  savedProject: CatalogSaved,
  describeError: DescribeCatalogError,
) {
  const moduleEditorOpen = ref(false);
  const editingProject = shallowRef<ApplicationProject>();
  const moduleDraft = ref(newModuleDraft());
  const moduleEditorTab = ref<"basic" | "build">("basic");
  const newRepositoryBranch = ref("main");
  const newRepositoryJenkinsCredential = ref("");
  const saving = ref(false);
  const formError = ref("");
  let revision = 0;
  let openedAt = 0;

  function onModuleKindChange(kind: ModuleKind) {
    if (!moduleDraft.value.id && !moduleDraft.value.runtimeMode) {
      moduleDraft.value.runtimeMode = kind === "FRONTEND" ? "STATIC" : "NATIVE";
    }
  }

  function editModule(item?: ProjectModule, suggestion?: InspectedModule) {
    const record = project.value;
    if (!record) return;
    ++revision;
    openedAt = navigation();
    editingProject.value = record;
    saving.value = false;
    newRepositoryBranch.value = "main";
    newRepositoryJenkinsCredential.value = "";
    moduleDraft.value = newModuleDraft(record.repositories[0]?.id, item);
    moduleEditorTab.value = "basic";
    formError.value = "";
    if (item && suggestion)
      applySuggestion(moduleDraft.value, item, suggestion);
    moduleEditorOpen.value = true;
  }

  async function saveModule() {
    const record = editingProject.value;
    const draft = moduleDraft.value;
    if (!record || saving.value || !draft.name.trim()) return;
    let edit = moduleEdit(draft);
    let repositories: RepositoryEdit[] | undefined;
    if (draft.repositoryId === separateRepository) {
      const url = draft.repositoryUrl.trim();
      if (!url) return;
      const existing = record.repositories.find((item) => item.url === url);
      const id = existing?.id ?? repositoryId();
      edit = moduleEdit(draft, id);
      if (!existing) {
        const credential = newRepositoryJenkinsCredential.value.trim();
        repositories = [
          {
            id,
            name: draft.name.trim(),
            url,
            branch: newRepositoryBranch.value.trim(),
            ...(credential && { jenkinsCredentialId: credential }),
          },
        ];
      }
    }
    const current = revision;
    const origin = openedAt;
    saving.value = true;
    formError.value = "";
    try {
      const saved = await saveModuleCatalog(record, [edit], repositories);
      if (current === revision) moduleEditorOpen.value = false;
      await savedProject(saved.project, origin, saved.moduleId);
    } catch (error) {
      if (current === revision)
        formError.value = describeError(
          error,
          "模块保存失败，请检查填写内容后重试",
        );
    } finally {
      if (current === revision) saving.value = false;
    }
  }

  onScopeDispose(() => {
    ++revision;
  });
  return {
    moduleEditorOpen,
    editingProject,
    moduleDraft,
    moduleEditorTab,
    newRepositoryBranch,
    newRepositoryJenkinsCredential,
    saving,
    formError,
    editModule,
    saveModule,
    onModuleKindChange,
    separateRepository,
  };
}

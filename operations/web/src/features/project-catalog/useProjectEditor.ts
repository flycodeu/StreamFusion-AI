import { onScopeDispose, ref } from "vue";
import { request } from "../../lib/http/api";
import type { ApplicationProject } from "./applicationProjects";
import type { CatalogSaved, DescribeCatalogError } from "./catalogTypes";

export function useProjectEditor(
  navigation: () => number,
  savedProject: CatalogSaved,
  describeError: DescribeCatalogError,
) {
  const rootPath = "/application-projects";
  const projectEditorOpen = ref(false);
  const saving = ref(false);
  const formError = ref("");
  let revision = 0;
  let openedAt = 0;
  const editingProject = ref<ApplicationProject>();
  const projectDraft = ref({
    code: "",
    name: "",
    description: "",
    repositoryUrl: "",
    branch: "",
    gitAccountId: "",
    jenkinsCredentialId: "",
  });

  function editProject(record?: ApplicationProject | null) {
    ++revision;
    openedAt = navigation();
    saving.value = false;
    editingProject.value = record ?? undefined;
    projectDraft.value = {
      code:
        record?.code && !record.code.startsWith("project-") ? record.code : "",
      name: record?.name ?? "",
      description: record?.description ?? "",
      repositoryUrl: record?.repositories[0]?.url ?? "",
      branch: record?.repositories[0]?.branch ?? "",
      gitAccountId: record?.repositories[0]?.gitAccountId ?? "",
      jenkinsCredentialId: record?.repositories[0]?.jenkinsCredentialId ?? "",
    };
    formError.value = "";
    projectEditorOpen.value = true;
  }

  async function saveProject() {
    if (saving.value || !projectDraft.value.name.trim()) return;
    const {
      code,
      name,
      description,
      repositoryUrl,
      branch,
      gitAccountId,
      jenkinsCredentialId,
    } = projectDraft.value;
    const record = editingProject.value;
    const current = revision;
    const origin = openedAt;
    const primary = record?.repositories[0];
    const accountChanged = gitAccountId !== (primary?.gitAccountId || "");
    const jenkinsCredentialChanged =
      jenkinsCredentialId.trim() !== (primary?.jenkinsCredentialId || "");
    const repoChanged =
      repositoryUrl.trim() &&
      (repositoryUrl.trim() !== primary?.url ||
        branch.trim() !== primary?.branch ||
        accountChanged ||
        jenkinsCredentialChanged);
    const cleanCode = code.trim().toLowerCase();
    const codeChanged = !!cleanCode && cleanCode !== (record?.code || "");
    saving.value = true;
    formError.value = "";
    try {
      const saved = await request<ApplicationProject>(
        record ? `${rootPath}/${record.id}/catalog` : `${rootPath}/catalog`,
        record ? "PATCH" : "POST",
        {
          version: record?.version,
          ...(codeChanged ? { code: cleanCode } : {}),
          name: name.trim(),
          description: description.trim(),
          repositories: repoChanged
            ? [
                {
                  id: primary?.id,
                  name: primary?.name ?? "主仓库",
                  url: repositoryUrl.trim(),
                  branch: branch.trim(),
                  ...(accountChanged ? { gitAccountId } : {}),
                  ...(jenkinsCredentialChanged
                    ? { jenkinsCredentialId: jenkinsCredentialId.trim() }
                    : {}),
                },
              ]
            : undefined,
        },
      );
      if (revision === current) projectEditorOpen.value = false;
      await savedProject(saved, origin, undefined, !record);
    } catch (error) {
      if (revision === current)
        formError.value = describeError(
          error,
          "项目保存失败，请检查填写内容后重试",
        );
    } finally {
      if (revision === current) saving.value = false;
    }
  }

  onScopeDispose(() => {
    ++revision;
  });
  return {
    projectEditorOpen,
    editingProject,
    projectDraft,
    saving,
    formError,
    editProject,
    saveProject,
  };
}

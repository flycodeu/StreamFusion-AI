import { onScopeDispose, ref, watch, type Ref } from "vue";
import type {
  ApplicationProject,
  InspectedModule,
  ProjectModule,
} from "../../applicationProjects";
import { useProjectInspection } from "../project-delivery/useProjectInspection";
import type { CatalogSaved, DescribeCatalogError } from "./catalogTypes";
import { saveModuleCatalog } from "./saveModuleCatalog";

export function useRepositorySuggestions(
  project: Ref<ApplicationProject | undefined>,
  navigation: () => number,
  savedProject: CatalogSaved,
  describeError: DescribeCatalogError,
  editModule: (module: ProjectModule, suggestion: InspectedModule) => void,
) {
  const saving = ref(false);
  const formError = ref("");
  const inspection = useProjectInspection(
    project,
    saving,
    formError,
    describeError,
  );
  let revision = 0;

  function openInspection(module?: ProjectModule) {
    ++revision;
    saving.value = false;
    return inspection.openInspection(module);
  }

  function reviewSuggestion(suggestion: InspectedModule) {
    const existing = inspection.reviewableModule(suggestion);
    if (!existing) return;
    inspection.inspectionOpen.value = false;
    editModule(existing, suggestion);
  }

  async function addSuggestions() {
    const record = project.value;
    const modules = inspection.selectedModuleEdits();
    if (!record || saving.value || !modules.length) return;
    const current = revision;
    const origin = navigation();
    saving.value = true;
    formError.value = "";
    try {
      const saved = await saveModuleCatalog(record, modules);
      if (current === revision) inspection.inspectionOpen.value = false;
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

  watch(
    inspection.inspectionOpen,
    (open) => {
      if (!open) {
        ++revision;
        saving.value = false;
      }
    },
    { flush: "sync" },
  );
  onScopeDispose(() => {
    ++revision;
  });
  return {
    ...inspection,
    openInspection,
    reviewSuggestion,
    addSuggestions,
    saving,
    formError,
  };
}

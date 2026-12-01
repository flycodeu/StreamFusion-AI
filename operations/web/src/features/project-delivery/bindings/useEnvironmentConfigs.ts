import { computed, ref, watch, type Ref } from "vue";
import { ElMessage } from "element-plus";
import type { request } from "../../../lib/http/api";
import type { SSHCredential } from "../../hosts/hosts";
import type {
  ModuleConfigTemplate,
  ProjectModule,
  ProjectServiceRegistration,
} from "../../project-catalog/applicationProjects";
import {
  defaultConfigFilename,
  initialConfigFiles,
  validConfigFilename,
  type EditableConfigFile,
} from "./environmentForm";

interface EnvironmentConfigOptions {
  projectId: string;
  moduleId: string;
  registration?: ProjectServiceRegistration;
  module: Readonly<Ref<ProjectModule | undefined>>;
  environmentName: Ref<string>;
  profile: Ref<string>;
  deployMode: Ref<string>;
  hostId: Ref<string>;
  formError: Ref<string>;
  signal: AbortSignal;
  request: typeof request;
  describe(error: unknown, fallback: string): string;
}

export function useEnvironmentConfigs({
  projectId,
  moduleId,
  registration,
  module,
  environmentName,
  profile,
  deployMode,
  hostId,
  formError,
  signal,
  request,
  describe,
}: EnvironmentConfigOptions) {
  const pulledTemplates = ref<ModuleConfigTemplate[]>(
    (module.value?.catalog?.configTemplates || []).filter((t) => validConfigFilename(t.filename)),
  );
  const pullingTemplates = ref(false);
  const loadingRemoteConfigs = ref(false);
  const addingConfigFile = ref(false);
  const newFilenameInput = ref("");

  function currentDefaultConfigFilename() {
    return defaultConfigFilename(
      module.value?.catalog?.kind,
      environmentName.value || "test",
      profile.value,
      deployMode.value,
    );
  }

  const configFiles = ref<EditableConfigFile[]>(
    initialConfigFiles(registration, currentDefaultConfigFilename()),
  );
  const activeConfigFilename = ref(configFiles.value[0]?.filename || "");
  const activeConfigFile = computed(() =>
    configFiles.value.find((f) => f.filename === activeConfigFilename.value) ||
    configFiles.value[0],
  );

  let selectionRevision = 0;
  watch([hostId, environmentName], () => {
    selectionRevision++;
    loadingRemoteConfigs.value = false;
    for (const file of configFiles.value) file.loading = false;
  }, { flush: "sync" });

  function isCurrentSelection(revision: number) {
    return !signal.aborted && revision === selectionRevision;
  }

  watch([environmentName, profile], () => {
    if (
      configFiles.value.length === 1 &&
      !configFiles.value[0].existsOnServer &&
      !configFiles.value[0].content &&
      !pulledTemplates.value.length
    ) {
      const nextName = currentDefaultConfigFilename();
      configFiles.value[0].filename = nextName;
      activeConfigFilename.value = nextName;
    }
  });

  function ensureActiveConfigFile(): EditableConfigFile {
    let file = activeConfigFile.value;
    if (!file) {
      const name = currentDefaultConfigFilename();
      file = {
        filename: name,
        content: "",
        baseline: "",
        existsOnServer: false,
      };
      configFiles.value.push(file);
      activeConfigFilename.value = name;
    }
    return file;
  }

  function appendToActiveConfig(snippet: string) {
    const file = ensureActiveConfigFile();
    const base = file.content.replace(/\s+$/, "");
    file.content = base ? `${base}\n\n${snippet.trimStart()}` : snippet.trimStart();
  }

  function applyTemplateToEditor(tpl: ModuleConfigTemplate) {
    if (!validConfigFilename(tpl.filename)) {
      formError.value = "配置文件只支持 .yml、.yaml 和 .properties。";
      return;
    }
    let file = configFiles.value.find((item) => item.filename === tpl.filename);
    if (!file) {
      file = {
        filename: tpl.filename,
        content: tpl.content,
        baseline: "",
        existsOnServer: false,
      };
      configFiles.value.push(file);
    } else {
      file.content = tpl.content;
    }
    activeConfigFilename.value = file.filename;
    ElMessage.success(`已加载仓库模板 ${tpl.filename}`);
  }

  async function pullRepoConfigTemplates(applyDefault = true) {
    if (pullingTemplates.value || !module.value) return;
    pullingTemplates.value = true;
    formError.value = "";
    try {
      const res = await request<{
        templates?: ModuleConfigTemplate[];
        profiles?: string[];
        defaultProfile?: string;
        defaultPort?: number;
      }>(
        `/application-projects/${projectId}/modules/${moduleId}/config-templates`,
        "POST",
        {},
        signal,
      );
      if (signal.aborted) return;
      const tpls = (res.templates || []).filter((tpl) => validConfigFilename(tpl.filename));
      pulledTemplates.value = tpls;
      if (!tpls.length) {
        ElMessage.info?.("仓库中没有 YAML 或 properties 配置模板，可以手动填写。");
        return;
      }
      if (applyDefault) {
        const targetProf = (profile.value || environmentName.value || "").trim().toLowerCase();
        const matched =
          tpls.find((t) => (t.profile || "").toLowerCase() === targetProf) ||
          tpls.find((t) => !t.profile) || (tpls.length === 1 ? tpls[0] : undefined);
        if (!matched) ElMessage.info?.("没有匹配当前环境的模板，请手动选用。");
        else if (configFiles.value.some((f) => f.filename === matched.filename && f.content.trim())) {
          ElMessage.info?.("已获取仓库模板。当前草稿已保留，可手动选用模板。");
        } else applyTemplateToEditor(matched);
      }
    } catch (error) {
      if (!signal.aborted) {
        formError.value = describe(error, "从仓库拉取配置模板失败");
      }
    } finally {
      pullingTemplates.value = false;
    }
  }

  async function readRemoteConfigFile(file: EditableConfigFile) {
    if (!hostId.value || !environmentName.value.trim()) return;
    file.loading = true;
    const revision = selectionRevision;
    const targetHost = hostId.value;
    const targetEnvironment = environmentName.value.trim();
    try {
      const qs = new URLSearchParams({
        hostId: targetHost,
        environment: targetEnvironment,
      });
      const res = await request<{
        exists?: boolean;
        content?: string;
      }>(
        `/application-projects/${projectId}/modules/${moduleId}/config-files/${encodeURIComponent(file.filename)}?${qs}`,
        "GET",
        undefined,
        signal,
      );
      if (!isCurrentSelection(revision)) return;
      file.existsOnServer = !!res.exists;
      if (res.exists && typeof res.content === "string" && !file.saved && file.content === file.baseline) {
        file.content = res.content;
      }
    } finally {
      if (isCurrentSelection(revision)) file.loading = false;
    }
  }

  async function loadRemoteConfigFiles(showToast = false) {
    if (!hostId.value || !environmentName.value.trim() || loadingRemoteConfigs.value) return;
    loadingRemoteConfigs.value = true;
    formError.value = "";
    const revision = selectionRevision;
    const targetHost = hostId.value;
    const targetEnvironment = environmentName.value.trim();
    try {
      const qs = new URLSearchParams({
        hostId: targetHost,
        environment: targetEnvironment,
      });
      const res = await request<{
        files?: { filename: string }[];
      }>(
        `/application-projects/${projectId}/modules/${moduleId}/config-files?${qs}`,
        "GET",
        undefined,
        signal,
      );
      if (!isCurrentSelection(revision)) return;
      const remoteList = (res.files || []).filter((file) => validConfigFilename(file.filename));
      for (const remote of remoteList) {
        let local = configFiles.value.find((f) => f.filename === remote.filename);
        if (!local) {
          local = {
            filename: remote.filename,
            content: "",
            baseline: "",
            existsOnServer: true,
          };
          configFiles.value.push(local);
        } else {
          local.existsOnServer = true;
        }
      }
      const target =
        configFiles.value.find((f) => f.filename === activeConfigFilename.value) ||
        configFiles.value[0];
      if (target) {
        activeConfigFilename.value = target.filename;
        if (target.existsOnServer) {
          await readRemoteConfigFile(target);
        }
      }
      if (isCurrentSelection(revision) && showToast) {
        ElMessage.success(
          remoteList.length
            ? `发现 ${remoteList.length} 份旧配置，选中文件可导入草稿`
            : "目标服务器暂无该环境的配置文件",
        );
      }
    } catch (error) {
      if (isCurrentSelection(revision) && showToast) {
        formError.value = describe(error, "读取服务器配置文件失败");
      }
    } finally {
      if (isCurrentSelection(revision)) loadingRemoteConfigs.value = false;
    }
  }

  async function selectConfigTab(filename: string) {
    activeConfigFilename.value = filename;
    const target = configFiles.value.find((f) => f.filename === filename);
    if (target && target.existsOnServer && !target.content && !target.loading && hostId.value) {
      try {
        await readRemoteConfigFile(target);
      } catch {
        /* User can inspect error via explicit server reload. */
      }
    }
  }

  function confirmAddConfigFile() {
    const clean = newFilenameInput.value.trim();
    if (!clean) return;
    if (!validConfigFilename(clean)) {
      formError.value = "请输入有效的 YAML 或 properties 文件名，如 application-test.yml。";
      return;
    }
    let existing = configFiles.value.find((f) => f.filename === clean);
    if (!existing) {
      existing = {
        filename: clean,
        content: "",
        baseline: "",
        existsOnServer: false,
      };
      configFiles.value.push(existing);
    }
    activeConfigFilename.value = existing.filename;
    newFilenameInput.value = "";
    addingConfigFile.value = false;
    formError.value = "";
  }

  function insertCredentialPlaceholder(cred: SSHCredential) {
    const file = ensureActiveConfigFile();
    const token = `\${SFOPS_CRED:${cred.name}}`;
    if (!file.content) {
      file.content = `# 引用凭据：${cred.name}\npassword: ${token}\n`;
    } else {
      file.content = `${file.content}${file.content.endsWith("\n") ? "" : "\n"}${token}\n`;
    }
    ElMessage.success(`已插入凭据占位符 ${token}`);
  }

  function removeActiveConfigFile() {
    const file = activeConfigFile.value;
    if (!file) return;
    const idx = configFiles.value.findIndex((f) => f.filename === file.filename);
    if (idx >= 0) configFiles.value.splice(idx, 1);
    activeConfigFilename.value = configFiles.value[0]?.filename || "";
  }

  return {
    configFiles,
    activeConfigFile,
    pulledTemplates,
    pullingTemplates,
    loadingRemoteConfigs,
    addingConfigFile,
    newFilenameInput,
    ensureActiveConfigFile,
    appendToActiveConfig,
    applyTemplateToEditor,
    pullRepoConfigTemplates,
    loadRemoteConfigFiles,
    selectConfigTab,
    confirmAddConfigFile,
    insertCredentialPlaceholder,
    removeActiveConfigFile,
  };
}

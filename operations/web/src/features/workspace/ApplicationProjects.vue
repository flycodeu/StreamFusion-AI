<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import {
  ElAlert,
  ElButton,
  ElDialog,
  ElDrawer,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElInput,
  ElOption,
  ElPagination,
  ElSelect,
  ElTabPane,
  ElTable,
  ElTableColumn,
  ElTabs,
  ElTag,
} from "element-plus";
import { ApiError, request } from "../../lib/http/api";
import { applicationWebLink } from "../../lib/navigation/applicationWebLink";
import type { Host } from "../hosts/hosts";
import type { LogSelection } from "../jobs/jobs";
import type { SoftwareInstance } from "../software/software";
import ProjectEnvironmentBinding from "../project-delivery/bindings/ProjectEnvironmentBinding.vue";
import ProjectJenkinsConnection from "../project-delivery/jenkins/ProjectJenkinsConnection.vue";
import ProjectServiceInstances from "../project-delivery/instances/ProjectServiceInstances.vue";
import {
  evaluateDependencyReadiness,
  moduleKinds,
  projectListPath,
  type ApplicationProject,
  type ApplicationProjectPage,
  type ProjectEnvironment,
  type ProjectGitAccount,
  type ProjectInstanceSource,
  type ProjectModule,
  type ProjectReleaseSource,
  type ProjectServiceRegistration,
} from "../project-catalog/applicationProjects";
import ProjectEditor from "../project-catalog/ProjectEditor.vue";
import ModuleEditor from "../project-catalog/ModuleEditor.vue";
import RepositorySuggestions from "../project-catalog/RepositorySuggestions.vue";
import { useProjectEditor } from "../project-catalog/useProjectEditor";
import { useModuleEditor } from "../project-catalog/useModuleEditor";
import { useRepositorySuggestions } from "../project-catalog/useRepositorySuggestions";
import { runtimeModeText } from "../project-catalog/modulePresets";

const props = defineProps<{ source?: ProjectInstanceSource; active?: boolean }>();
const emit = defineEmits<{
  "source-used": [];
  error: [unknown];
  "install-jenkins": [];
  "install-software": [payload: { search: string; hostId?: string }];
  "legacy-release": [ProjectReleaseSource, "publish" | "verify"];
  "legacy-tools": [page: "managed-instances" | "artifacts"];
  logs: [LogSelection];
}>();
const rootPath = "/application-projects";
const records = ref<ApplicationProject[]>([]);
const page = ref(1),
  pageSize = ref(10),
  total = ref(0);
const query = ref(""),
  queryInput = ref(""),
  archived = ref("false");
const loading = ref(false), saving = ref(false);
const listError = ref(""),
  formError = ref(""),
  archiveTarget = ref("");
const project = ref<ApplicationProject>();
const moduleDrawerOpen = ref(false);
const projectTab = ref<"modules" | "delivery">("modules");
const deliverySource = ref<ProjectInstanceSource>();
const selectedModuleId = ref("");
const primaryRepository = computed(() => project.value?.repositories[0]);
const hostNames = ref<Record<string, string>>({});
const projectHosts = ref<Host[]>([]);
const gitAccounts = ref<ProjectGitAccount[]>([]);
const softwareList = ref<SoftwareInstance[]>([]);
const moduleQuery = ref("");
const visibleModules = computed(() =>
  (project.value?.modules || []).filter((item) =>
    [item.name, item.directory, item.catalog?.description || "", item.catalog?.environment || ""].some(
      (text) => text.toLowerCase().includes(moduleQuery.value.trim().toLowerCase()),
    ),
  ),
);
function moduleEnvironments(moduleId: string) {
  return (project.value?.environments || []).flatMap((environment) =>
    environment.deployments
      .filter((registration) => registration.moduleId === moduleId)
      .map((registration) => ({ environment, registration })),
  );
}
const environmentBinding = ref<{
  moduleId: string;
  environment?: ProjectEnvironment;
  registration?: ProjectServiceRegistration;
  addingAlgorithmHost?: boolean;
}>();

const projectDeleteOpen = ref(false), moduleDeleteOpen = ref(false);
const projectDeleteTarget = ref<ApplicationProject>();
const moduleDeleteTarget = ref<{ project: ApplicationProject; module: ProjectModule; origin: number }>();
function missingDependenciesForModule(mod: ProjectModule) {
  const envs = moduleEnvironments(mod.id);
  const hostId = envs[0]?.registration.hostId || "";
  if (!hostId || !softwareList.value.length) return [];
  return evaluateDependencyReadiness(mod.catalog?.dependencies, hostId, softwareList.value)
    .filter((item) => !item.satisfied)
    .map((item) => ({ ...item, hostId }));
}
function moduleComputedUrls(mod: ProjectModule) {
  const urls: { label: string; url: string }[] = [];
  for (const row of moduleEnvironments(mod.id)) {
    const u = row.registration.computedAccessUrl || "";
    if (u && applicationWebLink(u)) {
      urls.push({ label: row.environment.name, url: u });
    }
  }
  if (!urls.length && mod.catalog?.accessUrl && applicationWebLink(mod.catalog.accessUrl)) {
    urls.push({ label: "", url: mod.catalog.accessUrl });
  }
  return urls;
}
function moduleDeployModeDisplay(mod: ProjectModule) {
  const modes = Array.from(
    new Set(
      moduleEnvironments(mod.id)
        .map((row) => row.registration.deployMode)
        .filter((v): v is string => !!v),
    ),
  );
  if (modes.length) return modes.map((m) => runtimeModeText(m)).join(" / ");
  return runtimeModeText(mod.catalog?.runtimeMode);
}
function projectCodeDisplay(record: ApplicationProject) {
  if (!record.code || record.code.startsWith("project-")) return "—";
  return record.code;
}
function projectEnvironmentsSummary(record: ApplicationProject) {
  const seen = new Set<string>();
  const items: string[] = [];
  for (const env of record.environments || []) {
    for (const dep of env.deployments || []) {
      const host = hostNames.value[dep.hostId];
      const text = host ? `${env.name} · ${host}` : env.name;
      if (!seen.has(text)) {
        seen.add(text);
        items.push(text);
      }
    }
  }
  return items;
}

let navigationRevision = 0;
const navigation = () => navigationRevision;
const projectEditor = useProjectEditor(navigation, editorSaved, describeError);
const moduleEditor = useModuleEditor(project, navigation, editorSaved, describeError);
const repositorySuggestions = useRepositorySuggestions(
  project, navigation, editorSaved, describeError, moduleEditor.editModule,
);
const { editModule } = moduleEditor;
const { openInspection, inspectionOpen } = repositorySuggestions;

function editProject(record: ApplicationProject | null | undefined = project.value) {
  projectEditor.editProject(record);
}

async function editorSaved(
  record: ApplicationProject, origin: number, moduleId?: string, created = false,
) {
  records.value = records.value.map((item) => item.id === record.id ? record : item);
  if (origin !== navigationRevision) return;
  showProject(record, moduleId ?? selectedModuleId.value);
  if (!created) return;
  query.value = "";
  queryInput.value = "";
  archived.value = "false";
  page.value = 1;
  await load(true);
}

let listController: AbortController | undefined;
let projectController: AbortController | undefined;
let searchTimer: ReturnType<typeof setTimeout> | undefined;

function describeError(error: unknown, fallback: string) {
  if (error instanceof ApiError && error.code === "AUTH_REQUIRED")
    emit("error", error);
  const message =
    error instanceof Error && /[\u4e00-\u9fff]/.test(error.message)
      ? error.message
      : fallback;
  const details =
    error instanceof ApiError
      ? [error.code, error.traceId, error.timestamp].filter(Boolean)
      : [];
  return [message, ...details].join(" · ");
}

async function load(preserveFocus = false) {
  listController?.abort();
  const controller = (listController = new AbortController());
  const focusRequested = props.source;
  loading.value = true;
  listError.value = "";
  try {
    const data = await request<ApplicationProjectPage>(
      projectListPath(page.value, pageSize.value, query.value, archived.value),
      "GET",
      undefined,
      controller.signal,
    );
    if (controller.signal.aborted) return;
    const last = Math.max(1, Math.ceil(data.total / pageSize.value));
    if (page.value > last) {
      page.value = last;
      return;
    }
    records.value = data.items;
    total.value = data.total;
    if (!preserveFocus && !focusRequested && !props.source && !projectController) {
      const next =
        data.items.find((item) => item.id === project.value?.id) || data.items[0];
      if (next)
        showProject(
          next,
          next.id === project.value?.id ? selectedModuleId.value : undefined,
        );
      else project.value = undefined;
    }
  } catch (error) {
    if (!controller.signal.aborted)
      listError.value = describeError(error, "项目列表读取失败，请刷新后重试");
  } finally {
    if (listController === controller) loading.value = false;
  }
}

function searchProjects() {
  query.value = queryInput.value;
  if (page.value !== 1) page.value = 1;
  else void load();
}
function clearProjectFilters() {
  queryInput.value = "";
  query.value = "";
  archived.value = "false";
  page.value = 1;
}

function showProject(
  record: ApplicationProject,
  moduleId = record.modules[0]?.id ?? "",
) {
  if (project.value?.id !== record.id) {
    ++navigationRevision;
    moduleQuery.value = "";
  }
  project.value = record;
  if (records.value.some((item) => item.id === record.id))
    records.value = records.value.map((item) =>
      item.id === record.id ? record : item,
    );
  selectedModuleId.value =
    record.modules.find((item) => item.id === moduleId)?.id ||
    record.modules[0]?.id ||
    "";
}

async function openProject(record: { id: string }, moduleId?: string) {
  if (project.value?.id !== record.id) ++navigationRevision;
  projectController?.abort();
  const controller = (projectController = new AbortController());
  listError.value = "";
  try {
    const detail = await request<ApplicationProject>(
      `${rootPath}/${record.id}`,
      "GET",
      undefined,
      controller.signal,
    );
    if (controller.signal.aborted) return false;
    showProject(detail, moduleId);
    return true;
  } catch (error) {
    if (!controller.signal.aborted)
      listError.value = describeError(error, "项目详情读取失败，请重新打开");
    return false;
  } finally {
    if (controller === projectController) projectController = undefined;
  }
}

async function openProjectDrawer(record: { id: string }, moduleId?: string) {
  projectTab.value = "modules";
  moduleDrawerOpen.value = true;
  await openProject(record, moduleId);
}

function openDelivery(moduleId: string, serviceInstanceId?: string) {
  if (!project.value) return;
  deliverySource.value = { projectId: project.value.id, moduleId, serviceInstanceId };
  projectTab.value = "delivery";
}

function editEnvironment(source: ProjectInstanceSource) {
  if (source.algorithmHostEnvironmentId) {
    const environment = project.value?.environments?.find((item) => item.id === source.algorithmHostEnvironmentId);
    const module = project.value?.modules.find((item) => item.id === source.moduleId);
    if (!environment || module?.catalog?.kind !== "ALGORITHM" ||
        !environment.deployments.some((row) => row.moduleId === source.moduleId && row.hostId)) return false;
    selectedModuleId.value = source.moduleId;
    environmentBinding.value = { moduleId: source.moduleId, environment, addingAlgorithmHost: true };
    return true;
  }
  const row = moduleEnvironments(source.moduleId).find(({ registration }) => registration.id === source.serviceInstanceId);
  if (!row) return false;
  selectedModuleId.value = source.moduleId;
  environmentBinding.value = { moduleId: source.moduleId, ...row };
  return true;
}

async function useSource(source: ProjectInstanceSource) {
  moduleQuery.value = "";
  environmentBinding.value = undefined;
  const opened = await openProject({ id: source.projectId }, source.moduleId);
  if (props.active === false || props.source !== source) return;
  if (opened && project.value?.id === source.projectId) {
    projectTab.value = "modules";
    moduleDrawerOpen.value = true;
    if (
      (source.serviceInstanceId || source.algorithmHostEnvironmentId) &&
      !editEnvironment(source)
    ) {
      emit("error", new Error("该运行配置已变更，请在项目详情中重新选择。"));
    }
  }
  emit("source-used");
}

async function setArchived(record: ApplicationProject, value: boolean) {
  if (saving.value) return;
  const origin = navigationRevision;
  saving.value = true;
  listError.value = "";
  try {
    await request(
      value
        ? `${rootPath}/${record.id}/archive`
        : `${rootPath}/${record.id}/catalog`,
      value ? "POST" : "PATCH",
      {
        version: record.version,
        ...(value ? {} : { archived: false }),
      },
    );
    archiveTarget.value = "";
    await load(origin !== navigationRevision);
  } catch (error) {
    listError.value = describeError(error, "归档状态更新失败，请刷新列表后重试");
  } finally {
    saving.value = false;
  }
}

function confirmProjectDeletion(record: ApplicationProject) {
  projectDeleteTarget.value = record;
  formError.value = "";
  projectDeleteOpen.value = true;
}

async function deleteProject() {
  const target = projectDeleteTarget.value;
  if (!target || !projectDeleteOpen.value || saving.value) return;
  const origin = navigationRevision;
  saving.value = true;
  formError.value = "";
  try {
    await request(`${rootPath}/${target.id}`, "DELETE", {
      version: target.version,
    });
    if (projectDeleteTarget.value?.id === target.id) projectDeleteOpen.value = false;
    const active = origin === navigationRevision && project.value?.id === target.id;
    if (active) moduleDrawerOpen.value = false;
    await load(!active);
  } catch (error) {
    formError.value = describeError(error, "项目删除失败，请刷新后重试");
  } finally {
    saving.value = false;
  }
}

function confirmModuleDeletion(item: ProjectModule) {
  if (!project.value) return;
  moduleDeleteTarget.value = { project: project.value, module: item, origin: navigationRevision };
  formError.value = "";
  moduleDeleteOpen.value = true;
}

async function deleteModule() {
  const target = moduleDeleteTarget.value;
  if (!target || !moduleDeleteOpen.value || saving.value) return;
  const record = target.project;
  saving.value = true;
  formError.value = "";
  try {
    const saved = await request<ApplicationProject>(
      `${rootPath}/${record.id}/modules/${target.module.id}`,
      "DELETE",
      { version: record.version },
    );
    const selected = saved.modules.some(
      (item) => item.id === selectedModuleId.value,
    )
      ? selectedModuleId.value
      : undefined;
    await editorSaved(saved, target.origin, selected);
    if (moduleDeleteTarget.value === target) moduleDeleteOpen.value = false;
  } catch (error) {
    if (error instanceof ApiError && error.code === "APPLICATION_MODULE_IN_USE") {
      formError.value = [
        "请先在「运行配置」移除该模块的环境",
        error.code,
        error.traceId,
        error.timestamp,
      ]
        .filter(Boolean)
        .join(" · ");
    } else {
      formError.value = describeError(error, "模块删除失败，请刷新后重试");
    }
  } finally {
    saving.value = false;
  }
}

watch([page, pageSize, archived], () => void load());
watch([pageSize, archived], () => {
  page.value = 1;
}, { flush: "sync" });
watch(query, () => {
  queryInput.value = query.value;
  if (searchTimer) clearTimeout(searchTimer);
  listController?.abort();
  searchTimer = setTimeout(() => {
    if (page.value === 1) void load();
    else page.value = 1;
  }, 250);
});
const lifetime = new AbortController();
watch(() => props.source, (source) => {
  if (source) void useSource(source);
});
function loadProjectInfrastructure() {
  void request<Host[]>("/hosts", "GET", undefined, lifetime.signal)
    .then((hosts) => {
      if (!lifetime.signal.aborted) {
        projectHosts.value = hosts;
        hostNames.value = Object.fromEntries(
          hosts.map((host) => [host.id, host.name]),
        );
      }
    })
    .catch((error) => {
      if (!lifetime.signal.aborted)
        listError.value = describeError(error, "服务器名称读取失败");
    });
  void request<{ items: SoftwareInstance[] }>("/software-instances?page=1&pageSize=100", "GET", undefined, lifetime.signal)
    .then((res) => {
      if (!lifetime.signal.aborted && res?.items)
        softwareList.value = res.items;
    })
    .catch(() => {});
}
watch(() => props.active, (active) => {
  if (active) loadProjectInfrastructure();
  else if (active === false) {
    ++navigationRevision;
    projectController?.abort();
    inspectionOpen.value = false;
  }
});
onMounted(() => {
  void load();
  if (props.source) void useSource(props.source);
  loadProjectInfrastructure();
  void request<ProjectGitAccount[]>("/git-accounts", "GET", undefined, lifetime.signal)
    .then((accounts) => {
      if (!lifetime.signal.aborted && Array.isArray(accounts))
        gitAccounts.value = accounts;
    })
    .catch(() => {});
});
onUnmounted(() => {
  lifetime.abort();
  listController?.abort();
  projectController?.abort();
  if (searchTimer) clearTimeout(searchTimer);
});
</script>

<template>
  <section class="content application-projects-page" aria-label="项目维护">
    <div class="panel-card">
      <div class="ops-el-toolbar">
        <div class="ops-el-toolbar-group">
          <ElInput
            v-model="queryInput"
            clearable
            placeholder="搜索项目名称或简称"
            style="width: 240px"
            @keyup.enter="searchProjects"
            @clear="searchProjects"
          />
          <ElSelect v-model="archived" style="width: 120px">
            <ElOption label="使用中" value="false" />
            <ElOption label="已归档" value="true" />
            <ElOption label="全部状态" value="all" />
          </ElSelect>
          <ElButton type="primary" :loading="loading" @click="searchProjects">
            搜索
          </ElButton>
          <ElButton @click="clearProjectFilters">清空</ElButton>
        </div>
        <div class="ops-el-toolbar-group">
          <span class="table-tip">双击行查看并配置项目模块</span>
          <ElButton
            type="primary"
            :disabled="saving"
            @click="editProject(null)"
          >
            + 新增项目
          </ElButton>
        </div>
      </div>

      <ElAlert
        v-if="listError"
        type="error"
        show-icon
        :closable="false"
        style="margin-top: 12px"
      >
        <div class="ops-alert-row">
          <span>{{ listError }}</span>
          <ElButton link type="primary" size="small" @click="load()">
            刷新
          </ElButton>
        </div>
      </ElAlert>

      <ElTable
        :data="records"
        row-key="id"
        border
        stripe
        v-loading="loading"
        style="width: 100%; margin-top: 14px"
        @row-dblclick="(row) => openProjectDrawer(row as ApplicationProject)"
      >
        <ElTableColumn type="index" label="#" width="52" align="center" />
        <ElTableColumn label="项目简称" width="135" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="mono-cell">{{ projectCodeDisplay(row as ApplicationProject) }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn prop="name" label="项目名称" min-width="180" show-overflow-tooltip />
        <ElTableColumn label="主 Git 仓库 / 分支" min-width="250" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.repositories?.length">
              {{ row.repositories[0].url }}
              <span v-if="row.repositories[0].branch" class="muted" style="margin-left: 6px">
                ({{ row.repositories[0].branch }})
              </span>
            </span>
            <span v-else class="muted">未配置</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="模块数" width="82" align="center">
          <template #default="{ row }">
            <span>{{ row.modules?.length ?? 0 }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="已配环境 / 服务器" min-width="200">
          <template #default="{ row }">
            <div v-if="projectEnvironmentsSummary(row as ApplicationProject).length" class="env-summary-list">
              <span
                v-for="item in projectEnvironmentsSummary(row as ApplicationProject)"
                :key="item"
                class="env-summary-item"
              >
                {{ item }}
              </span>
            </div>
            <span v-else class="muted">暂未绑定</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="状态" width="90" align="center">
          <template #default="{ row }">
            <span :class="row.archived ? 'muted' : 'status-active-text'">
              {{ row.archived ? "已归档" : "使用中" }}
            </span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="操作" width="185" fixed="right">
          <template #default="{ row }">
            <div class="table-actions">
              <ElButton
                link
                type="primary"
                size="small"
                @click="openProjectDrawer(row as ApplicationProject)"
              >
                模块管理
              </ElButton>
              <ElButton
                v-if="!row.archived"
                link
                type="primary"
                size="small"
                @click="editProject(row as ApplicationProject)"
              >
                编辑
              </ElButton>
              <ElDropdown trigger="click">
                <ElButton link size="small">更多 ▾</ElButton>
                <template #dropdown>
                  <ElDropdownMenu>
                    <ElDropdownItem
                      v-if="row.archived"
                      @click="setArchived(row as ApplicationProject, false)"
                    >
                      恢复使用
                    </ElDropdownItem>
                    <ElDropdownItem
                      v-else
                      @click="
                        archiveTarget = row.id;
                        openProjectDrawer(row as ApplicationProject);
                      "
                    >
                      归档项目
                    </ElDropdownItem>
                    <ElDropdownItem
                      divided
                      @click="confirmProjectDeletion(row as ApplicationProject)"
                    >
                      删除项目
                    </ElDropdownItem>
                  </ElDropdownMenu>
                </template>
              </ElDropdown>
            </div>
          </template>
        </ElTableColumn>
        <template #empty>
          <ElEmpty
            :description="loading ? '正在读取…' : '暂无项目，点击右上角「+ 新增项目」创建'"
          />
        </template>
      </ElTable>

      <div v-if="total > 0" class="ops-el-pager">
        <ElPagination
          v-model:current-page="page"
          v-model:page-size="pageSize"
          :page-sizes="[10, 20, 50]"
          :total="total"
          background
          layout="total, sizes, prev, pager, next"
        />
      </div>
    </div>

    <ElDrawer
      :model-value="moduleDrawerOpen && active !== false"
      :title="
        project
          ? `${project.name}${projectCodeDisplay(project) !== '—' ? ' (' + projectCodeDisplay(project) + ')' : ''}`
          : '项目详情'
      "
      size="min(1160px, 95vw)"
      append-to-body
      destroy-on-close
      @close="active !== false && (moduleDrawerOpen = false)"
    >
      <template v-if="project">
        <div class="drawer-meta-strip">
          <div class="meta-strip-items">
            <span>
              <label>主仓库：</label>
              <code>{{ primaryRepository?.url || "未配置" }}</code>
              <template v-if="primaryRepository?.branch">
                <span class="muted">（分支 {{ primaryRepository.branch }}）</span>
              </template>
            </span>
            <span>
              <label>状态：</label>
              <span>{{ project.archived ? "已归档" : "使用中" }}</span>
            </span>
            <ProjectJenkinsConnection
              :key="project.id"
              :project-id="project.id"
              :archived="project.archived"
              @error="emit('error', $event)"
              @install="emit('install-jenkins')"
            />
          </div>
          <div class="meta-strip-actions">
            <ElButton
              v-if="!project.archived"
              size="small"
              @click="editProject(project)"
            >
              编辑项目
            </ElButton>
          </div>
        </div>

        <ElAlert
          v-if="archiveTarget === project.id"
          type="warning"
          show-icon
          :closable="false"
          style="margin-bottom: 12px"
        >
          <div class="ops-alert-row">
            <span>归档「{{ project.name }}」后，将停止新的 QA 构建与部署操作，确定归档？</span>
            <div class="ops-alert-actions">
              <ElButton size="small" @click="archiveTarget = ''">取消</ElButton>
              <ElButton
                type="danger"
                size="small"
                :loading="saving"
                @click="setArchived(project, true)"
              >
                确认归档
              </ElButton>
            </div>
          </div>
        </ElAlert>

        <ElTabs v-model="projectTab">
          <ElTabPane label="模块与配置" name="modules" />
          <ElTabPane label="交付与运行" name="delivery" />
        </ElTabs>

        <ProjectServiceInstances
          v-if="projectTab === 'delivery'"
          :key="project.id"
          :fixed-project="project"
          :hosts="projectHosts"
          :source="deliverySource"
          @source-used="deliverySource = undefined"
          @maintain="editEnvironment"
          @release="emit('legacy-release', $event, 'publish')"
          @verify="emit('legacy-release', $event, 'verify')"
          @logs="emit('logs', $event)"
          @error="emit('error', $event)"
        />
        <div
          v-if="projectTab === 'delivery' && project.environments?.some(env => env.deployments.some(deployment => deployment.managedInstanceId))"
          class="ops-el-toolbar-group"
        >
          <ElButton link @click="emit('legacy-tools', 'managed-instances')">旧版上线目标</ElButton>
          <ElButton link @click="emit('legacy-tools', 'artifacts')">旧版制品库</ElButton>
        </div>

        <template v-if="projectTab === 'modules'">
        <div class="ops-el-toolbar" style="margin-bottom: 12px">
          <div class="ops-el-toolbar-group">
            <ElInput
              v-model="moduleQuery"
              clearable
              placeholder="筛选模块名称、目录或所需环境"
              style="width: 260px"
            />
          </div>
          <div v-if="!project.archived" class="ops-el-toolbar-group">
            <ElButton :disabled="saving" @click="openInspection()">
              识别仓库模块
            </ElButton>
            <ElButton
              type="primary"
              :disabled="saving"
              @click="editModule()"
            >
              + 添加模块
            </ElButton>
          </div>
        </div>

        <ElTable
          :data="visibleModules"
          row-key="id"
          border
          stripe
          style="width: 100%"
        >
          <ElTableColumn type="index" label="#" width="48" align="center" />
          <ElTableColumn prop="name" label="模块名称" min-width="135" show-overflow-tooltip />
          <ElTableColumn label="模块描述" min-width="140" show-overflow-tooltip>
            <template #default="{ row }">
              <span>{{ row.catalog?.description || "—" }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="模块类型" width="84" align="center">
            <template #default="{ row }">
              <span>{{ moduleKinds[(row as ProjectModule).catalog?.kind || "OTHER"] }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="源码目录" min-width="145" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="mono-cell">{{ row.directory || "." }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="所需环境与依赖" min-width="210">
            <template #default="{ row }">
              <div class="env-req-cell">
                <span>{{ row.catalog?.environment || "未定义" }}</span>
                <span
                  v-if="row.catalog?.dependencies?.length"
                  class="muted"
                  style="font-size: 12px"
                >
                  依赖：{{ row.catalog.dependencies.join("、") }}
                </span>
                <div
                  v-if="missingDependenciesForModule(row as ProjectModule).length"
                  class="dep-missing-row"
                >
                  <ElButton
                    v-for="miss in missingDependenciesForModule(row as ProjectModule)"
                    :key="miss.name"
                    link
                    type="warning"
                    size="small"
                    @click="emit('install-software', { search: miss.searchTerm, hostId: miss.hostId })"
                  >
                    未登记 {{ miss.searchTerm }}
                  </ElButton>
                </div>
              </div>
            </template>
          </ElTableColumn>
          <ElTableColumn label="部署形态" width="130">
            <template #default="{ row }">
              <span>{{ moduleDeployModeDisplay(row as ProjectModule) }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="运行环境 / 服务器" min-width="195">
            <template #default="{ row }">
              <div v-if="moduleEnvironments(row.id).length" class="env-list">
                <div
                  v-for="envRow in moduleEnvironments(row.id)"
                  :key="envRow.registration.id"
                  class="env-item"
                >
                  <ElButton
                    v-if="!project.archived"
                    link
                    type="primary"
                    size="small"
                    @click="
                      selectedModuleId = row.id;
                      environmentBinding = { moduleId: row.id, ...envRow };
                    "
                  >
                    {{ envRow.environment.name }}
                  </ElButton>
                  <span v-else>{{ envRow.environment.name }}</span>
                  <span class="muted">
                    {{ hostNames[envRow.registration.hostId] || "服务器待核对" }}
                    <template v-if="envRow.registration.servicePort || envRow.registration.nginx?.listenPort">
                      · :{{ envRow.registration.nginx?.listenPort || envRow.registration.servicePort }}
                    </template>
                  </span>
                </div>
              </div>
              <ElButton
                v-else-if="!project.archived"
                link
                type="primary"
                size="small"
                @click="
                  selectedModuleId = row.id;
                  environmentBinding = { moduleId: row.id };
                "
              >
                  + 添加部署草稿
              </ElButton>
              <span v-else class="muted">—</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="模块地址（自动）" min-width="175" show-overflow-tooltip>
            <template #default="{ row }">
              <div v-if="moduleComputedUrls(row as ProjectModule).length" class="env-list">
                <a
                  v-for="entry in moduleComputedUrls(row as ProjectModule)"
                  :key="entry.label + entry.url"
                  class="table-link"
                  :href="entry.url"
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  <template v-if="entry.label">{{ entry.label }} · </template>{{ entry.url }}
                </a>
              </div>
              <span v-else class="muted">待配置端口</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="操作" width="165" fixed="right">
            <template #default="{ row }">
              <div v-if="!project.archived" class="table-actions">
                <ElButton
                  link
                  type="primary"
                  size="small"
                  @click="
                    selectedModuleId = row.id;
                    editModule(row as ProjectModule);
                  "
                >
                  编辑
                </ElButton>
                <ElButton
                  link
                  type="primary"
                  size="small"
                  @click="
                    selectedModuleId = row.id;
                    environmentBinding = {
                      moduleId: row.id,
                      ...moduleEnvironments(row.id)[0],
                    };
                  "
                >
                  部署草稿
                </ElButton>
                <ElDropdown trigger="click">
                  <ElButton link size="small">更多 ▾</ElButton>
                  <template #dropdown>
                    <ElDropdownMenu>
                      <ElDropdownItem
                        v-if="moduleEnvironments(row.id).length"
                        @click="
                          selectedModuleId = row.id;
                          environmentBinding = { moduleId: row.id };
                        "
                      >
                        添加运行环境
                      </ElDropdownItem>
                      <ElDropdownItem @click="openDelivery(row.id)">
                        查看交付与运行
                      </ElDropdownItem>
                      <ElDropdownItem @click="openInspection(row as ProjectModule)">
                        识别此模块
                      </ElDropdownItem>
                      <ElDropdownItem
                        divided
                        @click="confirmModuleDeletion(row as ProjectModule)"
                      >
                        删除模块
                      </ElDropdownItem>
                    </ElDropdownMenu>
                  </template>
                </ElDropdown>
              </div>
              <span v-else class="muted">—</span>
            </template>
          </ElTableColumn>
          <template #empty>
            <ElEmpty
              :description="
                moduleQuery
                  ? '没有匹配的模块'
                  : '还没有模块，点击右上方「+ 添加模块」或「识别仓库模块」'
              "
            />
          </template>
        </ElTable>
        </template>
      </template>
    </ElDrawer>

    <ProjectEditor :editor="projectEditor" :git-accounts="gitAccounts" />

    <ProjectEnvironmentBinding
      v-if="environmentBinding && project"
      :visible="active !== false"
      :project="project"
      :module-id="environmentBinding.moduleId"
      :environment="environmentBinding.environment"
      :registration="environmentBinding.registration"
      :adding-algorithm-host="environmentBinding.addingAlgorithmHost"
      :software-list="softwareList"
      @install-software="emit('install-software', $event)"
      @saved="showProject($event, selectedModuleId)"
      @close="environmentBinding = undefined"
      @error="emit('error', $event)"
    />

    <ElDialog
      v-model="projectDeleteOpen"
      title="删除项目"
      width="min(440px, 94vw)"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!saving"
      :show-close="!saving"
    >
      <p class="dialog-copy">
        删除「{{ projectDeleteTarget?.name }}」的项目档案及其配置后无法恢复。
      </p>
      <ElAlert
        v-if="formError"
        type="error"
        show-icon
        :closable="false"
        :title="formError"
        style="margin-bottom: 12px"
      />
      <div class="dialog-footer-actions">
        <ElButton :disabled="saving" @click="projectDeleteOpen = false">
          取消
        </ElButton>
        <ElButton type="danger" :loading="saving" @click="deleteProject">
          {{ saving ? "正在删除…" : "确认删除" }}
        </ElButton>
      </div>
    </ElDialog>

    <ElDialog
      v-model="moduleDeleteOpen"
      title="删除模块"
      width="min(460px, 94vw)"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!saving"
      :show-close="!saving"
    >
      <p class="dialog-copy">
        删除「{{ moduleDeleteTarget?.module.name }}」的模块记录后无法恢复。
      </p>
      <ElAlert
        v-if="formError"
        type="error"
        show-icon
        :closable="false"
        :title="formError"
        style="margin-bottom: 12px"
      />
      <div class="dialog-footer-actions">
        <ElButton
          v-if="
            project &&
            moduleDeleteTarget &&
            formError.includes('APPLICATION_MODULE_IN_USE')
          "
          :disabled="saving"
          @click="
            moduleDeleteOpen = false;
            environmentBinding = {
              moduleId: moduleDeleteTarget.module.id,
              ...moduleEnvironments(moduleDeleteTarget.module.id)[0],
            };
          "
        >
          查看运行配置
        </ElButton>
        <ElButton :disabled="saving" @click="moduleDeleteOpen = false">
          取消
        </ElButton>
        <ElButton type="danger" :loading="saving" @click="deleteModule">
          {{ saving ? "正在删除…" : "确认删除" }}
        </ElButton>
      </div>
    </ElDialog>

    <ModuleEditor :editor="moduleEditor" />

    <RepositorySuggestions :editor="repositorySuggestions" :project="project" :git-accounts="gitAccounts" />
  </section>
</template>

<style scoped>
.application-projects-page {
  min-width: 0;
}
.table-tip {
  font-size: 12px;
  color: var(--muted);
}
.mono-cell {
  font: 12px/1.5 var(--mono);
  color: #475569;
}
.env-summary-list,
.env-req-cell,
.env-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.env-summary-item {
  font-size: 12px;
  color: #334155;
}
.env-item {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 8px;
}
.status-active-text {
  color: #15803d;
}
.table-actions,
.dialog-footer-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.dialog-footer-actions {
  justify-content: flex-end;
  margin-top: 8px;
}
.drawer-meta-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 16px;
  padding: 10px 14px;
  margin-bottom: 14px;
  background: #f8fafc;
  border: 1px solid var(--border);
  border-radius: 6px;
  font-size: 13px;
}
.meta-strip-items {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 20px;
  min-width: 0;
}
.meta-strip-items label {
  color: var(--muted);
}
.meta-strip-items code {
  font-family: var(--mono);
  font-size: 12px;
}
.table-link {
  color: var(--el-color-primary);
  text-decoration: none;
}
.table-link:hover {
  text-decoration: underline;
}
.dialog-copy {
  margin: 0 0 12px;
  line-height: 1.6;
}
.dep-missing-row {
  display: flex;
  flex-wrap: wrap;
  gap: 2px 8px;
}
@media (max-width: 600px) {
  .form-pair,
  .source-picker {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>

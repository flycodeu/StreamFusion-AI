<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ElAlert,
  ElButton,
  ElDialog,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElMessage,
  ElMessageBox,
  ElRadioButton,
  ElRadioGroup,
  ElTable,
  ElTableColumn,
  ElTag,
} from 'element-plus'
import { Plus, Refresh } from '@element-plus/icons-vue'
import { ApiError, errorText, requestJson, requestJsonWithTrace } from '../../api/client'
import ErrorDetails from '../../components/ErrorDetails.vue'
import { sessionState } from '../../session/state'
import { observationRatio, observationSummary, queueNotice, useInference } from '../inference/monitor'
import { fmtDateTime } from '../resources/format'
import LivePreviewDialog, { type LivePreviewTarget } from './LivePreviewDialog.vue'
import LocalTaskWorkbench from './LocalTaskWorkbench.vue'
import TaskDetailDrawer from './TaskDetailDrawer.vue'
import type { TaskNotice } from './useLocalTaskForm'
import { taskScenarioNames, type CatalogResponse, type LocalTaskItem } from './localTypes'
import {
  ACTIVE_PREVIEW_STATES,
  platformTaskName,
  requestHint,
  runStateLabel,
  runStateTone,
  type PlatformTaskItem,
  type UnifiedRow,
} from './taskStates'

const localItems = ref<LocalTaskItem[]>([])
const platformItems = ref<PlatformTaskItem[]>([])
const catalog = ref<CatalogResponse>({
  runtimeOnline: false,
  models: [],
  scenarios: [],
  runningTasks: null,
  maxTasks: null,
  availableSlots: null,
})
const filterOrigin = ref<'ALL' | 'LOCAL' | 'PLATFORM'>('ALL')
const loading = ref(false)
const loadError = shallowRef<unknown>(null)
const lastLoadedAt = ref<string | null>(null)
const actionError = shallowRef<TaskNotice | null>(null)
const selected = ref<UnifiedRow | null>(null)
const workbenchVisible = ref(false)
const editingTask = ref<LocalTaskItem | null>(null)
const livePreviewVisible = ref(false)
const livePreviewTarget = ref<LivePreviewTarget | null>(null)
const busyKey = ref<string | null>(null)
const { snapshot, subscriptions, sync, warning } = useInference()
const route = useRoute()
const router = useRouter()
const modelFilter = computed(() => typeof route.query.model === 'string' ? route.query.model : '')
const missingModelData = computed(() => Boolean(modelFilter.value && lastLoadedAt.value && !snapshot.value))
const ready = computed(() => Boolean(lastLoadedAt.value && !missingModelData.value))
let timer: ReturnType<typeof setInterval>
let seq = 0

const isAdmin = computed(() => Boolean(sessionState.user?.isSuperuser))

const allRows = computed<UnifiedRow[]>(() => {
  const localRows: UnifiedRow[] = localItems.value.map((t) => ({
    rowKey: `local-${t.id}`,
    origin: 'LOCAL',
    localId: t.id,
    name: t.name,
    taskId: t.taskId,
    sourceDisplay: t.sourceDisplay,
    version: t.version,
    scenario: t.scenario,
    desiredState: t.desiredState,
    actualState: t.actualState,
    phase: t.phase,
    runId: t.runId,
    workerPid: t.workerPid,
    previewMode: t.previewMode,
    previewRawEnabled: t.previewRawEnabled,
    reasonCode: t.reasonCode,
    traceId: t.traceId,
    digestShort: t.digestShort,
    specJson: t.specJson,
  }))
  const platformRows: UnifiedRow[] = platformItems.value.map((p) => ({
    rowKey: `plat-${p.assignmentId}-${p.version}`,
    origin: 'PLATFORM',
    name: platformTaskName(p),
    taskId: p.taskId,
    assignmentId: p.assignmentId,
    sourceDisplay: '',
    version: p.version,
    scenario: p.scenario,
    desiredState: p.desiredState,
    actualState: p.actualState,
    phase: p.phase,
    runId: p.runId,
    workerPid: p.workerPid,
    previewMode: p.previewMode,
    previewRawEnabled: p.previewRawEnabled,
    leaseUntil: p.leaseUntil,
    reasonCode: p.reasonCode,
    traceId: p.traceId,
    digestShort: p.digestShort,
    specJson: p.specJson,
  }))
  return [...localRows, ...platformRows]
})

const rows = computed(() => allRows.value
  .filter((r) => filterOrigin.value === 'ALL' || r.origin === filterOrigin.value)
  .map((r) => ({ ...r, ...taskMetrics(r), hint: requestHint(r) }))
  .filter((r) => !modelFilter.value || r.models.some((s) => s.model.modelCode === modelFilter.value)),
)
const actionsWidth = computed(() => {
  if (isAdmin.value && rows.value.some((row) => row.origin === 'LOCAL')) return 214
  return rows.value.some(canLivePreview) ? 136 : 80
})

function clearFilters(): void {
  filterOrigin.value = 'ALL'
  if (modelFilter.value) void router.replace({ name: 'tasks' })
}
function modelsFor(row: UnifiedRow) {
  return subscriptions.value.get(row.runId ?? '') ?? []
}
function taskMetrics(row: UnifiedRow) {
  const models = modelsFor(row)
  const members = models
    .filter(({ model }) => !modelFilter.value || model.modelCode === modelFilter.value)
    .map(({ member }) => member)
  const bindings = members.flatMap((member) => member.bindings)
  return {
    models,
    binding: bindings.sort((a, b) => observationRatio(a) - observationRatio(b))[0],
    notice: queueNotice(members, warning.value || loadError.value ? null : snapshot.value?.sampledAt),
  }
}
const selectedNotice = computed(() => rows.value.find((r) => r.rowKey === selected.value?.rowKey)?.notice)
const totals = computed(() => {
  const list = rows.value
  const count = (...states: string[]) => list.filter((r) => states.includes(r.actualState)).length
  return {
    running: count('RUNNING'),
    waiting: count('PREPARING', 'CONNECTING', 'PENDING_START'),
    issues: count('FAILED', 'DEGRADED', 'RECONNECTING', 'REJECTED'),
    occupied: list.filter((r) => modelsFor(r).length).length,
  }
})

async function load(quiet = false): Promise<void> {
  const token = ++seq
  loading.value = !quiet
  if (!quiet) actionError.value = null
  try {
    const [platform, local, catRes] = await Promise.all([
      requestJsonWithTrace<{ items: PlatformTaskItem[] }>('/node/api/tasks/'),
      requestJsonWithTrace<{ items: LocalTaskItem[] }>('/node/api/local-tasks/'),
      requestJson<CatalogResponse>('/node/api/local-tasks/catalog/'),
      sync(),
    ])
    if (token !== seq) return
    if (!Array.isArray(platform.data?.items) || !Array.isArray(local.data?.items) || !Array.isArray(catRes?.scenarios)) {
      throw new ApiError(200, 'INVALID_RESPONSE', '无法读取任务列表')
    }
    platformItems.value = platform.data.items.map((item) => ({ ...item, traceId: item.traceId ?? platform.traceId }))
    localItems.value = local.data.items.map((item) => ({ ...item, traceId: item.traceId ?? local.traceId }))
    catalog.value = catRes
    lastLoadedAt.value = new Date().toISOString()
    loadError.value = null
    if (selected.value) selected.value = allRows.value.find((r) => r.rowKey === selected.value?.rowKey) ?? null
  } catch (err) {
    if (token !== seq) return
    loadError.value = err
  } finally {
    if (token === seq) loading.value = false
  }
}

function canLivePreview(row: UnifiedRow): boolean {
  return Boolean(
    row.runId &&
      ACTIVE_PREVIEW_STATES.has(row.actualState) &&
      row.previewMode !== 'OFF',
  )
}

function openLivePreview(row: UnifiedRow): void {
  if (!row.runId) return
  livePreviewTarget.value = {
    taskId: row.taskId,
    name: row.name,
    runId: row.runId,
    origin: row.origin,
    previewMode: row.previewMode,
    previewRawEnabled: row.previewRawEnabled,
  }
  livePreviewVisible.value = true
}

function openCreate(): void {
  actionError.value = null
  editingTask.value = null
  workbenchVisible.value = true
}

function onSaved(notice?: TaskNotice): void {
  actionError.value = notice ?? null
  void load(true)
}

async function openEdit(row: UnifiedRow): Promise<void> {
  if (!row.localId) return
  actionError.value = null
  try {
    const res = await requestJson<{ item: LocalTaskItem }>(`/node/api/local-tasks/${row.localId}/`)
    editingTask.value = res.item
    workbenchVisible.value = true
  } catch (err) {
    actionError.value = { error: err, subject: `编辑任务 ${row.taskId}`, text: errorText(err, '暂时无法读取任务配置，请稍后重试。') }
  }
}

async function toggleRun(row: UnifiedRow, start: boolean): Promise<void> {
  if (!row.localId) return
  busyKey.value = row.rowKey
  actionError.value = null
  try {
    await requestJson(`/node/api/local-tasks/${row.localId}/${start ? 'start' : 'stop'}/`, {
      method: 'POST',
    })
    ElMessage.success(start ? '已请求启动任务' : '已请求停止任务')
    await load()
  } catch (err) {
    const action = start ? '启动' : '停止'
    actionError.value = {
      error: err,
      subject: `${action}任务 ${row.taskId}`,
      text: errorText(err, `任务未能${action}，请刷新查看状态。`, 'write'),
    }
    await load(true)
  } finally {
    busyKey.value = null
  }
}

async function removeTask(row: UnifiedRow): Promise<void> {
  if (!row.localId) return
  try {
    await ElMessageBox.confirm(`确认删除本地任务「${row.name}」？已产生的历史事件仍会保留。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  busyKey.value = row.rowKey
  actionError.value = null
  try {
    await requestJson(`/node/api/local-tasks/${row.localId}/`, { method: 'DELETE' })
    ElMessage.success('本地任务已删除')
    await load()
  } catch (err) {
    actionError.value = { error: err, subject: `删除任务 ${row.taskId}`, text: errorText(err, '删除任务失败，请刷新查看状态。', 'write') }
    await load(true)
  } finally {
    busyKey.value = null
  }
}

let refreshing = false
onMounted(() => {
  void load()
  timer = setInterval(async () => {
    if (document.hidden || refreshing || loading.value || workbenchVisible.value || busyKey.value) return
    refreshing = true
    try { await load(true) } finally { refreshing = false }
  }, 5000)
})
onUnmounted(() => clearInterval(timer))
</script>

<template>
  <div class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <span class="sf-section-title">节点任务管理</span>
        <span v-if="ready" class="sf-count-pill">共 {{ rows.length }} 条</span>
        <ElTag v-if="modelFilter" closable @close="router.replace({ name: 'tasks' })">{{ modelFilter }}</ElTag>
        <ElRadioGroup v-if="ready" v-model="filterOrigin" size="small">
          <ElRadioButton value="ALL">全部</ElRadioButton>
          <ElRadioButton value="LOCAL">本地任务</ElRadioButton>
          <ElRadioButton value="PLATFORM">平台任务</ElRadioButton>
        </ElRadioGroup>
      </div>
      <div class="sf-toolbar-group">
        <ElButton v-if="!loadError" size="small" :icon="Refresh" :loading="loading" @click="load()">刷新</ElButton>
        <ElButton v-if="isAdmin" type="primary" size="small" :icon="Plus" :disabled="loading" @click="openCreate">
          新建本地任务
        </ElButton>
      </div>
    </div>

    <ElAlert v-if="actionError" type="error" :title="actionError.text" show-icon @close="actionError = null">
      <ErrorDetails :error="actionError.error" :subject="actionError.subject" />
    </ElAlert>
    <ElAlert
      v-if="loadError"
      :title="lastLoadedAt
        ? `更新失败，以下为 ${fmtDateTime(lastLoadedAt)} 的任务数据。`
        : errorText(loadError, '暂时无法读取任务')"
      :type="lastLoadedAt ? 'warning' : 'error'"
      show-icon
      :closable="false"
    >
      <ElButton size="small" :loading="loading" @click="load()">重新加载</ElButton>
      <ErrorDetails :error="loadError" subject="读取任务列表" />
    </ElAlert>
    <div v-else-if="!lastLoadedAt" role="status" class="sf-card">正在读取任务…</div>
    <ElAlert
      v-if="lastLoadedAt && warning"
      :title="missingModelData ? '暂时无法按模型筛选任务，请刷新或清除筛选。'
        : snapshot ? '模型占用更新失败，仍显示上次采集的数据。' : '暂时无法读取模型占用，请稍后刷新。'"
      type="warning"
      show-icon
      :closable="false"
    >
      <ElButton v-if="missingModelData" size="small" @click="clearFilters">清除筛选</ElButton>
    </ElAlert>

    <section v-if="ready || snapshot" class="sf-toolbar-card" aria-label="运行总览">
      <div v-if="ready" class="sf-toolbar-group run-stats">
        <strong>运行总览</strong>
        <span>运行中 <b>{{ totals.running }}</b></span>
        <span>待启动 <b>{{ totals.waiting }}</b></span>
        <span :class="{ issue: totals.issues }">异常 <b>{{ totals.issues }}</b></span>
        <span>占用模型的任务 <b>{{ snapshot ? totals.occupied : '—' }}</b></span>
      </div>
      <div v-if="snapshot" class="sf-toolbar-group">
        <span class="sf-section-sub">采集于 {{ fmtDateTime(snapshot.sampledAt) }}</span>
        <ElButton link type="primary" @click="router.push({ name: 'resources' })">
          节点占用 {{ snapshot.occupied ?? '—' }} / {{ snapshot.maxTasks ?? '—' }} 路
        </ElButton>
      </div>
    </section>

    <section v-if="ready" class="sf-card">
      <ElTable :data="rows" border row-key="rowKey" style="width: 100%">
        <template #empty>
          <ElEmpty v-if="modelFilter || filterOrigin !== 'ALL'" :image-size="64" description="没有符合条件的任务">
            <ElButton @click="clearFilters">清除筛选</ElButton>
          </ElEmpty>
          <ElEmpty v-else :image-size="64" description="暂无任务" />
        </template>
        <ElTableColumn label="任务与来源" min-width="172">
          <template #default="{ row }">
            <div class="task-name">{{ row.name }}</div>
            <div class="run-sub">{{ row.origin === 'LOCAL' ? '本地任务' : '平台下发' }}</div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="实际状态" min-width="118">
          <template #default="{ row }">
            <div class="run-state-cell">
              <ElTag :type="runStateTone(row.actualState)" effect="light">
                {{ runStateLabel(row.actualState, row.phase) }}
              </ElTag>
              <span v-if="row.hint" class="run-sub">{{ row.hint }}</span>
              <span v-if="row.reasonCode === 'MODEL_CAPACITY_EXCEEDED'" class="run-sub issue">模型名额已满</span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="场景" min-width="142">
          <template #default="{ row }">
            {{ taskScenarioNames(row.scenario) }}
            <div v-if="row.binding" class="run-sub">
              {{ observationSummary(row.binding) }}
            </div>
            <div v-if="row.notice" class="run-sub issue">{{ row.notice.summary }}</div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="操作" :width="actionsWidth" align="center">
          <template #default="{ row }">
            <div class="task-actions">
              <ElButton v-if="canLivePreview(row as UnifiedRow)" link type="primary" @click="openLivePreview(row as UnifiedRow)">
                实时预览
              </ElButton>
              <ElButton
                v-if="row.origin === 'LOCAL' && isAdmin"
                link
                :type="row.desiredState === 'RUNNING' ? 'warning' : 'primary'"
                :loading="busyKey === row.rowKey"
                :disabled="Boolean(busyKey)"
                @click="toggleRun(row as UnifiedRow, row.desiredState !== 'RUNNING')"
              >
                {{ row.desiredState === 'RUNNING' ? '停止' : '启动' }}
              </ElButton>
              <ElButton link type="primary" @click="selected = row as UnifiedRow">详情</ElButton>
              <ElDropdown v-if="row.origin === 'LOCAL' && isAdmin" trigger="click">
                <ElButton link type="primary" :disabled="Boolean(busyKey)">更多</ElButton>
                <template #dropdown>
                  <ElDropdownMenu>
                    <ElDropdownItem @click="openEdit(row as UnifiedRow)">编辑</ElDropdownItem>
                    <ElDropdownItem @click="removeTask(row as UnifiedRow)">删除</ElDropdownItem>
                  </ElDropdownMenu>
                </template>
              </ElDropdown>
            </div>
          </template>
        </ElTableColumn>
      </ElTable>
    </section>
    <ElDialog
      v-model="workbenchVisible"
      fullscreen
      append-to-body
      destroy-on-close
      :show-close="false"
      class="task-workbench-dialog"
    >
      <LocalTaskWorkbench
        v-if="workbenchVisible"
        :editing-task="editingTask"
        :catalog="catalog"
        @close="workbenchVisible = false"
        @saved="onSaved"
      />
    </ElDialog>

    <LivePreviewDialog v-model:visible="livePreviewVisible" :target="livePreviewTarget" />

    <TaskDetailDrawer
      :row="selected"
      :read-at="lastLoadedAt"
      :stale="Boolean(loadError)"
      :metrics-stale="Boolean(warning)"
      :notice="selectedNotice"
      :subscriptions="selected ? modelsFor(selected) : []"
      :can-preview="Boolean(selected && canLivePreview(selected))"
      @close="selected = null"
      @open-preview="openLivePreview"
    />
  </div>
</template>

<style scoped>
.run-stats { gap: 18px; font-variant-numeric: tabular-nums; }
.run-stats span { font-size: 13px; }
.run-stats b { font-size: 17px; padding-left: 4px; }
.issue, .run-sub.issue { color: var(--el-color-warning-dark-2); }
.task-name { font-weight: 600; overflow-wrap: anywhere; }
.task-actions { display: flex; align-items: center; justify-content: center; gap: 10px; flex-wrap: wrap; }
.task-actions :deep(.el-button) { margin: 0; padding: 3px 0; }
.run-state-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
}

.run-sub {
  font-size: 13px;
  color: var(--sf-text-secondary);
}
</style>

<style>
.task-workbench-dialog {
  display: flex;
  flex-direction: column;
  width: 100vw !important;
  height: 100dvh !important;
  max-width: none !important;
  max-height: none !important;
  margin: 0 !important;
  padding: 0 !important;
  border-radius: 0 !important;
  overflow: hidden !important;
}

.task-workbench-dialog .el-dialog__header {
  display: none !important;
}

.task-workbench-dialog .el-dialog__body {
  flex: 1 1 0 !important;
  height: 0 !important;
  min-height: 0 !important;
  padding: 0 !important;
  overflow: hidden !important;
}
</style>

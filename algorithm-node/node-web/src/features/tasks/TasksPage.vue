<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDialog,
  ElEmpty,
  ElMessage,
  ElMessageBox,
  ElRadioButton,
  ElRadioGroup,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import { Plus, Refresh, VideoPlay } from '@element-plus/icons-vue'
import { errorText, requestJson } from '../../api/client'
import { sessionState } from '../../session/state'
import LivePreviewDialog, { type LivePreviewTarget } from './LivePreviewDialog.vue'
import LocalTaskWorkbench from './LocalTaskWorkbench.vue'
import TaskDetailDrawer from './TaskDetailDrawer.vue'
import type { CatalogResponse, LocalTaskItem } from './localTypes'
import {
  ACTIVE_PREVIEW_STATES,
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
const error = ref('')
const selected = ref<UnifiedRow | null>(null)
const workbenchVisible = ref(false)
const editingTask = ref<LocalTaskItem | null>(null)
const livePreviewVisible = ref(false)
const livePreviewTarget = ref<LivePreviewTarget | null>(null)
const busyKey = ref<string | null>(null)
let seq = 0

const isAdmin = computed(() => Boolean(sessionState.user?.isSuperuser))

const rows = computed<UnifiedRow[]>(() => {
  const localRows: UnifiedRow[] = localItems.value.map((t) => ({
    rowKey: `local-${t.id}`,
    origin: 'LOCAL',
    localId: t.id,
    name: t.name,
    taskId: t.taskId,
    sourceDisplay: t.sourceDisplay,
    version: t.version,
    scenario: t.scenario,
    desiredState: t.desiredState === 'RUNNING' ? '运行中 (期望)' : '已停止 (期望)',
    actualState: t.actualState,
    phase: t.phase,
    runId: t.runId,
    workerPid: t.workerPid,
    previewMode: t.previewMode,
    previewRawEnabled: t.previewRawEnabled,
    reasonCode: t.reasonCode,
    message: t.message,
    digestShort: t.digestShort,
    specJson: t.specJson,
    rawLocal: t,
  }))
  const platformRows: UnifiedRow[] = platformItems.value.map((p) => ({
    rowKey: `plat-${p.assignmentId}-${p.version}`,
    origin: 'PLATFORM',
    name: p.taskId,
    taskId: p.taskId,
    sourceDisplay: `分配 ${p.assignmentId}`,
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
    message: p.message,
    digestShort: p.digestShort,
    specJson: p.specJson,
  }))
  const combined = [...localRows, ...platformRows]
  if (filterOrigin.value === 'ALL') return combined
  return combined.filter((r) => r.origin === filterOrigin.value)
})

async function load(): Promise<void> {
  const token = ++seq
  loading.value = true
  error.value = ''
  try {
    const [platRes, localRes, catRes] = await Promise.all([
      requestJson<{ items: PlatformTaskItem[]; total: number }>('/node/api/tasks/'),
      requestJson<{ items: LocalTaskItem[]; total: number }>('/node/api/local-tasks/'),
      requestJson<CatalogResponse>('/node/api/local-tasks/catalog/'),
    ])
    if (token !== seq) return
    platformItems.value = platRes.items
    localItems.value = localRes.items
    catalog.value = catRes
  } catch (err) {
    if (token !== seq) return
    error.value = errorText(err, '读取节点任务失败')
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
  editingTask.value = null
  workbenchVisible.value = true
}

async function openEdit(row: UnifiedRow): Promise<void> {
  if (!row.localId) return
  try {
    const res = await requestJson<{ item: LocalTaskItem }>(`/node/api/local-tasks/${row.localId}/`)
    editingTask.value = res.item
    workbenchVisible.value = true
  } catch (err) {
    error.value = errorText(err, '读取任务详情失败')
  }
}

async function toggleRun(row: UnifiedRow, start: boolean): Promise<void> {
  if (!row.localId) return
  busyKey.value = row.rowKey
  error.value = ''
  try {
    await requestJson(`/node/api/local-tasks/${row.localId}/${start ? 'start' : 'stop'}/`, {
      method: 'POST',
    })
    ElMessage.success(start ? '任务已下发启动' : '任务已停止')
    await load()
  } catch (err) {
    error.value = errorText(err, start ? '启动任务失败' : '停止任务失败')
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
  try {
    await requestJson(`/node/api/local-tasks/${row.localId}/`, { method: 'DELETE' })
    ElMessage.success('本地任务已删除')
    await load()
  } catch (err) {
    error.value = errorText(err, '删除本地任务失败')
  } finally {
    busyKey.value = null
  }
}

onMounted(() => void load())
</script>

<template>
  <div class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <span class="sf-section-title">节点任务管理</span>
        <span class="sf-count-pill">共 {{ rows.length }} 条</span>
        <span v-if="catalog.runtimeOnline" class="sf-count-pill">
          并发 {{ catalog.runningTasks ?? 0 }} / {{ catalog.maxTasks ?? '—' }}
        </span>
        <ElRadioGroup v-model="filterOrigin" size="small">
          <ElRadioButton value="ALL">全部</ElRadioButton>
          <ElRadioButton value="LOCAL">本地任务</ElRadioButton>
          <ElRadioButton value="PLATFORM">平台任务</ElRadioButton>
        </ElRadioGroup>
      </div>
      <div class="sf-toolbar-group">
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load">刷新</ElButton>
        <ElButton v-if="isAdmin" type="primary" size="small" :icon="Plus" :disabled="loading" @click="openCreate">
          新建本地任务
        </ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />

    <section class="sf-card">
      <ElTable
        v-loading="loading"
        :data="rows"
        border
        :row-key="(r: UnifiedRow) => r.rowKey"
        style="width: 100%"
      >
        <template #empty>
          <ElEmpty :image-size="64" description="暂无任务，可点击右上角「新建本地任务」直接添加 RTSP 或视频文件任务" />
        </template>
        <ElTableColumn label="来源" width="84" align="center">
          <template #default="{ row }">
            <ElTag
              size="small"
              :type="(row as UnifiedRow).origin === 'LOCAL' ? 'success' : 'info'"
              effect="plain"
            >
              {{ (row as UnifiedRow).origin === 'LOCAL' ? '本地' : '平台' }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="任务名称 / ID" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="run-state-cell">
              <span>{{ (row as UnifiedRow).name }}</span>
              <span class="run-sub sf-mono">{{ (row as UnifiedRow).taskId }} · v{{ (row as UnifiedRow).version }}</span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="视频源" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ (row as UnifiedRow).sourceDisplay }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="场景 / 模型" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <ElTag size="small" effect="plain">{{ (row as UnifiedRow).scenario }}</ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn prop="desiredState" label="期望状态" min-width="120" />
        <ElTableColumn label="执行状态" min-width="145">
          <template #default="{ row }">
            <div class="run-state-cell">
              <ElTag
                size="small"
                :type="runStateTone((row as UnifiedRow).actualState)"
                effect="plain"
              >
                {{ runStateLabel((row as UnifiedRow).actualState, (row as UnifiedRow).phase) }}
              </ElTag>
              <span v-if="(row as UnifiedRow).phase" class="run-sub sf-mono">
                {{ (row as UnifiedRow).phase }}
                <template v-if="(row as UnifiedRow).workerPid">
                  · PID {{ (row as UnifiedRow).workerPid }}
                </template>
              </span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="操作" width="260" fixed="right" align="center">
          <template #default="{ row }">
            <ElButton
              v-if="canLivePreview(row as UnifiedRow)"
              link
              type="primary"
              :icon="VideoPlay"
              @click="openLivePreview(row as UnifiedRow)"
            >
              实时预览
            </ElButton>
            <template v-if="(row as UnifiedRow).origin === 'LOCAL' && isAdmin">
              <ElButton
                v-if="(row as UnifiedRow).rawLocal?.desiredState !== 'RUNNING'"
                link
                type="success"
                :loading="busyKey === (row as UnifiedRow).rowKey"
                @click="toggleRun(row as UnifiedRow, true)"
              >
                启动
              </ElButton>
              <ElButton
                v-else
                link
                type="warning"
                :loading="busyKey === (row as UnifiedRow).rowKey"
                @click="toggleRun(row as UnifiedRow, false)"
              >
                停止
              </ElButton>
              <ElButton link type="primary" @click="openEdit(row as UnifiedRow)">编辑</ElButton>
              <ElButton link type="danger" @click="removeTask(row as UnifiedRow)">删除</ElButton>
            </template>
            <ElButton link type="primary" @click="selected = row as UnifiedRow">详情</ElButton>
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
        @saved="load"
      />
    </ElDialog>

    <LivePreviewDialog v-model:visible="livePreviewVisible" :target="livePreviewTarget" />

    <TaskDetailDrawer
      :row="selected"
      :can-preview="Boolean(selected && canLivePreview(selected))"
      @close="selected = null"
      @open-preview="openLivePreview"
    />
  </div>
</template>

<style scoped>
.run-state-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
}

.run-sub {
  font-size: 11px;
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

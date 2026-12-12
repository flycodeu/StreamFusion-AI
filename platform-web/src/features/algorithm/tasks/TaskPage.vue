<script setup lang="ts">
/* global setInterval, clearInterval, document, window */
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  ElAlert,
  ElButton,
  ElCheckbox,
  ElDialog,
  ElEmpty,
  ElFormItem,
  ElIcon,
  ElInput,
  ElMessage,
  ElMessageBox,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  ElTooltip,
  vLoading,
} from 'element-plus'
import { Document, Grid, List, Plus, Refresh, VideoCamera } from '@element-plus/icons-vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import TaskRowActions from './TaskRowActions.vue'
import TablePanel from '../../../components/table/TablePanel.vue'
import FilterBar from '../../../components/ui/FilterBar.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import * as api from './api/api'
import { ApiRequestError } from '../../../lib/http/error'
import { actualStatusTag, type Receipt, type Task } from './model'
import { sourceDisplay } from './sourceHealth'
import {
  applicationLabel,
  outcomeUnknown,
  requestedAction,
  taskListStatus,
  taskStatus,
} from './taskFeedback'
import { operatorErrorMessage } from '../../../lib/http/feedback'
import { findPreviewPath } from '../../../router/menuPath'
import { sessionState } from '../../../session/state'
import ResultScopeTree from '../results/ResultScopeTree.vue'
import { allVisible, type Scope } from '../results/model'
import type { TaskDetailPayload } from './TaskDetailDrawer.vue'

const TaskDetailDrawer = defineAsyncComponent(() => import('./TaskDetailDrawer.vue'))
const TaskEditor = defineAsyncComponent(() => import('./TaskEditor.vue'))
const TaskResultsDrawer = defineAsyncComponent(() => import('./TaskResultsDrawer.vue'))
const TaskLivePreview = defineAsyncComponent(() => import('./TaskLivePreview.vue'))

defineOptions({ name: 'AlgorithmTasks' })

type ViewMode = 'card' | 'table'
const VIEW_STORAGE_KEY = 'sf:algorithm:tasks:view-mode'

function readSavedViewMode(): ViewMode {
  try {
    const saved = window.localStorage.getItem(VIEW_STORAGE_KEY)
    return saved === 'table' ? 'table' : 'card'
  } catch {
    return 'card'
  }
}

const actualOptions = [
  'WAITING_NODE',
  'PENDING_SYNC',
  'STARTING',
  'RUNNING',
  'REJECTED',
  'FAILED',
  'STOPPING',
  'STOPPED',
  'LEASE_EXPIRED',
  'LOST',
]
const pageSizeOptions = [12, 24, 48, 96]

const viewMode = ref<ViewMode>(readSavedViewMode())
const size = ref(12)
const page = ref(1)
const total = ref(0)
const runningCount = ref<number | null>(null)
const rows = ref<Task[]>([])
const displayRows = computed(() =>
  rows.value.map((task) => ({
    ...task,
    source: sourceDisplay(task),
  })),
)
const sourceFaults = computed(() => displayRows.value.filter((row) => row.source?.fault).length)
const healthySources = computed(
  () =>
    displayRows.value.filter((row) => row.source && row.sourceHealth?.sourceState === 'HEALTHY')
      .length,
)
const keyword = ref('')
const camera = ref('')
const scenario = ref('')
const actual = ref('')
const filters = ref<Record<string, string>>({})
const scope = ref(allVisible())
const scopeOpen = ref(false)
const scopeName = ref('')
const treeRevision = ref(0)
const router = useRouter()
const previewPath = computed(() => findPreviewPath(sessionState.me?.routes ?? []))
const liveTask = ref<Task>()

function canLivePreview(row: Task) {
  return (
    row.actualState === 'RUNNING' &&
    (row.previewPolicy === 'ALWAYS' || row.previewPolicy === 'ON_DEMAND')
  )
}

function canPreview(row: Task) {
  return canLivePreview(row) || Boolean(previewPath.value)
}

function openTaskPreview(row: Task) {
  if (canLivePreview(row)) liveTask.value = row
  else openCameraPreview(row)
}

const uncertain = ref<{ id: string; advice: string }>()
const error = ref<unknown>()
const busy = ref(false)
const edit = ref(false)
const initial = ref<TaskDetailPayload>()

const detailOpen = ref(false)
const detailMounted = ref(false)
const detailInfo = ref<TaskDetailPayload>()

const resultsOpen = ref(false)
const resultsMounted = ref(false)
const resultsTask = ref<{ id: string; name: string } | null>(null)

const removed = ref<(Receipt & { name: string }) | null>(null)
const cleanupTip = ref('')

const write = api.writer()
const { run, loading: fetching, captureScope, error: listError } = useAsyncLoader()
const background = ref(false)
const loading = computed(() => fetching.value && !background.value)
const detailRefreshError = ref<unknown>()

const hasFilters = computed(
  () => scope.value.scopeMode === 'SELECTED' || Object.keys(filters.value).length > 0,
)
const initialCardLoading = computed(() => loading.value && !rows.value.length)

function setViewMode(next: ViewMode) {
  viewMode.value = next
  try {
    window.localStorage.setItem(VIEW_STORAGE_KEY, next)
  } catch {
    // Ignore storage quota or privacy-mode errors
  }
}

function search() {
  filters.value = Object.fromEntries(
    Object.entries({
      keyword: keyword.value.trim(),
      cameraName: camera.value.trim(),
      scenarioName: scenario.value.trim(),
      actual: actual.value,
    }).filter(([, v]) => v),
  )
  page.value = 1
  void load()
}

function reset() {
  keyword.value = ''
  camera.value = ''
  scenario.value = ''
  actual.value = ''
  scope.value = allVisible()
  search()
}

function selectScope(next: Scope) {
  scope.value = next
  scopeOpen.value = false
  checked.value = []
  page.value = 1
  void load()
}

function refresh() {
  treeRevision.value++
  return load()
}

function openCameraPreview(task: Task) {
  if (!previewPath.value) return
  void router.push({
    path: previewPath.value,
    query: { mode: 'device', channelId: task.cameraId, profileId: task.streamProfileId },
  })
}

function clearList() {
  rows.value = []
  checked.value = []
  total.value = 0
  runningCount.value = null
}

let previousQuery = ''
async function load(quiet = false) {
  background.value = quiet
  const query = {
    ...filters.value,
    ...(scope.value.cameraIds[0] ? { cameraId: scope.value.cameraIds[0] } : {}),
    ...(scope.value.groupIds[0] ? { groupId: scope.value.groupIds[0] } : {}),
    page: page.value,
    size: size.value,
  }
  const key = JSON.stringify(query)
  if (previousQuery !== key) clearList()
  previousQuery = key
  await run(
    async (current) => {
      try {
        return await api.tasks(query)
      } catch (cause) {
        if (current() && cause instanceof ApiRequestError && [401, 403].includes(cause.status ?? 0))
          clearList()
        throw cause
      }
    },
    (result) => {
      rows.value = result.items
      checked.value = checked.value.filter((id) => result.items.some((t) => t.id === id))
      total.value = result.total
      runningCount.value = result.runningCount
      if (!result.items.length && page.value > 1) {
        page.value = Math.max(1, Math.ceil(total.value / size.value))
        void load()
      }
    },
  )
}

async function perform(fn: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = null
  uncertain.value = undefined
  try {
    await fn()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') error.value = e
  } finally {
    busy.value = false
  }
}

async function openEditor(t?: Task) {
  await perform(async () => {
    initial.value = t ? await api.detail(t.id) : undefined
    detailOpen.value = false
    edit.value = true
  })
}

async function inspect(t: Pick<Task, 'id'>) {
  await perform(async () => {
    const wasOpen = detailOpen.value
    const info = await api.detail(t.id)
    if (wasOpen && !detailOpen.value) return
    detailRefreshError.value = undefined
    detailInfo.value = info
    detailMounted.value = true
    detailOpen.value = true
  })
}

async function viewStatus(id: string) {
  edit.value = false
  await inspect({ id })
  void refresh()
}

function finishEdit(message: string) {
  edit.value = false
  ElMessage.success(message)
  void refresh()
}

async function act(t: Task, op: 'start' | 'stop' | 'delete') {
  await perform(async () => {
    if (op === 'delete') {
      await ElMessageBox.confirm(
        `删除「${t.name}」后将停止分析并移出列表，历史检测结果会继续保留。`,
        '删除任务',
        { confirmButtonText: '确认删除', cancelButtonText: '取消', type: 'warning' },
      )
      removed.value = { ...(await write('/' + t.id, 'DELETE', undefined, t.version)), name: t.name }
      cleanupTip.value = ''
      if (detailInfo.value?.task.id === t.id) {
        detailOpen.value = false
        detailInfo.value = undefined
      }
    } else {
      const verb = op === 'start' ? '启动' : '停止'
      try {
        await write('/' + t.id + '/' + op, 'POST', { version: t.version })
      } catch (e) {
        if (outcomeUnknown(e))
          uncertain.value = {
            id: t.id,
            advice: '暂时无法确认这次' + verb + '结果。请先查看任务状态。',
          }
        throw e
      }
      ElMessage.info('已请求' + verb + '「' + t.name + '」。')
      if (detailOpen.value && detailInfo.value?.task.id === t.id) {
        detailInfo.value = await api.detail(t.id)
      }
    }
    await refresh()
  })
}

const checked = ref<string[]>([])
type DeleteItem = {
  task: Task
  send: ReturnType<typeof api.writer>
  receipt?: Receipt
  failure?: string
  conflict?: boolean
}
const batch = ref<DeleteItem[]>([])
function checkTask(id: string, value: boolean) {
  checked.value = value
    ? [...new Set([...checked.value, id])]
    : checked.value.filter((v) => v !== id)
}
async function removeSelected(retry: boolean) {
  const active = captureScope()
  await perform(async () => {
    const selected = retry
      ? batch.value.filter((v) => v.failure)
      : rows.value
          .filter((t) => checked.value.includes(t.id))
          .map((task) => ({ task, send: api.writer() }) as DeleteItem)
    if (!selected.length) return
    const changed: string[] = []
    for (const item of selected.filter((item) => item.conflict)) {
      const latest = (await api.detail(item.task.id)).task
      if (!active()) return
      changed.push(latest.name)
      item.task = latest
    }
    await ElMessageBox.confirm(
      (changed.length ? '以下任务已更新：' + changed.join('、') + '。' : '') +
        `删除选中的 ${selected.length} 个任务并停止分析？历史检测结果将保留。`,
      '批量删除任务',
      { type: 'warning' },
    )
    if (!active()) return
    if (!retry) batch.value = selected
    for (const item of batch.value.filter((v) => !v.receipt)) {
      if (!active()) return
      try {
        item.receipt = await item.send('/' + item.task.id, 'DELETE', undefined, item.task.version)
        item.failure = undefined
        if (detailInfo.value?.task.id === item.task.id) {
          detailOpen.value = false
          detailInfo.value = undefined
        }
      } catch (e) {
        item.conflict = e instanceof ApiRequestError && e.code === 'VERSION_CONFLICT'
        item.failure = outcomeUnknown(e)
          ? '暂时无法确认删除结果，请先刷新列表。'
          : operatorErrorMessage(e, '删除任务')
      }
    }
    checked.value = []
    await refresh()
  })
}
async function refreshBatch() {
  await perform(async () => {
    for (const item of batch.value) {
      if (item.receipt)
        item.receipt.actualState = (await api.deletionStatus(item.receipt.operationId)).cleanupState
    }
  })
}

async function refreshCleanup() {
  const entry = removed.value
  if (!entry) return
  await perform(async () => {
    const op = await api.deletionStatus(entry.operationId)
    entry.actualState = op.cleanupState
    cleanupTip.value = `最新停止状态：${taskStatus(op.cleanupState)}`
  })
}

function openResults(t?: Task) {
  resultsTask.value = t ? { id: t.id, name: t.name } : null
  resultsMounted.value = true
  resultsOpen.value = true
}

function actualDotTone(tone: string): string {
  if (tone === 'success') return 'is-success'
  if (tone === 'warning') return 'is-warning'
  if (tone === 'danger') return 'is-danger'
  return 'is-muted'
}

function pendingAction(row: Task) {
  const change = applicationLabel(row)
  return [
    requestedAction(row),
    change && (row.actualState === 'RUNNING' ? '设置应用中' : '设置待确认'),
  ]
    .filter(Boolean)
    .join(' · ')
}

let timer: ReturnType<typeof setInterval> | undefined
let pollingDetail = false

function needsRefresh(task: Task) {
  return task.desiredState === 'RUNNING' || task.actualState === 'STOPPING'
}

async function poll() {
  if (
    document.hidden ||
    busy.value ||
    fetching.value ||
    edit.value ||
    resultsOpen.value ||
    liveTask.value
  )
    return
  if (!detailOpen.value) {
    if (rows.value.some(needsRefresh)) await load(true)
    return
  }
  const info = detailInfo.value
  if (pollingDetail || !info || !needsRefresh(info.task)) return
  const active = captureScope()
  const current = () => active() && detailOpen.value && !busy.value && detailInfo.value === info
  pollingDetail = true
  try {
    const next = await api.detail(info.task.id)
    if (!current()) return
    // Preserve the drawer identity so its diagnostics and selected version stay in place.
    Object.assign(info, next)
    detailRefreshError.value = undefined
  } catch (cause) {
    if (!current()) return
    if (cause instanceof ApiRequestError && [401, 403, 404].includes(cause.status ?? 0)) {
      detailOpen.value = false
      detailInfo.value = undefined
      error.value = cause
      void load()
    } else {
      detailRefreshError.value = cause
    }
  } finally {
    pollingDetail = false
  }
}

onMounted(() => {
  void load()
  timer = setInterval(poll, 2000)
  document.addEventListener('visibilitychange', poll)
})

onBeforeUnmount(() => {
  clearInterval(timer)
  document.removeEventListener('visibilitychange', poll)
})
</script>

<template>
  <div class="content-page">
    <FilterBar class="tasks-filter" :loading="loading" @search="search" @reset="reset">
      <ElFormItem label="任务名称">
        <ElInput v-model="keyword" clearable placeholder="输入任务名称" class="task-filter-input" />
      </ElFormItem>
      <ElFormItem label="监控通道">
        <ElInput v-model="camera" clearable placeholder="输入通道名称" class="task-filter-input" />
      </ElFormItem>
      <ElFormItem label="检测场景">
        <ElInput
          v-model="scenario"
          clearable
          placeholder="场景名称或编码"
          class="task-filter-input"
        />
      </ElFormItem>
      <ElFormItem label="运行状态">
        <ElSelect
          v-model="actual"
          clearable
          placeholder="全部"
          class="task-filter-select task-filter-select--wide"
        >
          <ElOption
            v-for="v in actualOptions"
            :key="v"
            :value="v"
            :label="v === 'STOPPED' ? '已停止或草稿' : taskStatus(v)"
          />
        </ElSelect>
      </ElFormItem>
    </FilterBar>

    <RequestError v-if="!detailOpen" :error="error" action="处理任务" :advice="uncertain?.advice" />
    <ElButton v-if="uncertain && !detailOpen" @click="viewStatus(uncertain.id)"
      >查看任务状态</ElButton
    >

    <ElAlert
      v-if="removed"
      type="info"
      show-icon
      closable
      class="cleanup-banner"
      @close="
        () => {
          removed = null
          cleanupTip = ''
        }
      "
    >
      <template #title>
        <div class="cleanup-banner__row">
          <span> 已提交删除「{{ removed.name }}」。检测状态 </span>
          <ElTag :type="actualStatusTag(removed.actualState)" size="small" effect="plain">
            {{ taskStatus(removed.actualState) }}
          </ElTag>
          <details class="table-secondary">
            <summary>排查信息</summary>
            任务 ID {{ removed.taskId }} · 操作 ID {{ removed.operationId }}
          </details>
          <span v-if="cleanupTip" class="table-secondary">{{ cleanupTip }}</span>
          <ElButton size="small" :loading="busy" @click="refreshCleanup">刷新停止状态</ElButton>
        </div>
      </template>
    </ElAlert>

    <ElAlert
      v-if="batch.length"
      title="批量删除结果"
      type="info"
      show-icon
      :closable="true"
      class="cleanup-banner"
      @close="batch = []"
    >
      <div class="batch-result-list">
        <div v-for="item in batch" :key="item.task.id" class="batch-result-item">
          <span>{{ item.task.name }}</span>
          <ElTag
            size="small"
            effect="plain"
            :type="item.receipt ? actualStatusTag(item.receipt.actualState) : 'danger'"
          >
            {{ item.receipt ? taskStatus(item.receipt.actualState) : item.failure || '正在删除' }}
          </ElTag>
        </div>
      </div>
      <div class="batch-result-actions">
        <ElButton link type="primary" :disabled="busy" @click="refreshBatch">刷新停止状态</ElButton>
        <ElButton
          v-if="batch.some((v) => v.failure)"
          link
          type="warning"
          :disabled="busy"
          @click="removeSelected(true)"
          >重试失败项</ElButton
        >
      </div>
    </ElAlert>
    <div class="task-browser">
      <div class="task-scope" :class="{ 'is-open': scopeOpen }">
        <ElButton class="scope-toggle" :aria-expanded="scopeOpen" @click="scopeOpen = !scopeOpen">{{
          scopeOpen ? '收起选择' : '选择相机'
        }}</ElButton>
        <span class="scope-current">{{
          scope.scopeMode === 'SELECTED' ? scopeName : '全部相机'
        }}</span>
        <ResultScopeTree
          task-view
          :model-value="scope"
          :refresh-key="treeRevision"
          @select-name="scopeName = $event"
          @update:model-value="selectScope"
        />
      </div>
      <TablePanel
        class="task-table-panel"
        :initial-loading="viewMode === 'table' && initialCardLoading"
      >
        <template #actions>
          <ElButton type="primary" :icon="Plus" @click="openEditor()">新增任务</ElButton>
          <ElButton :icon="Document" @click="openResults()">全部结果</ElButton>
          <span v-if="total > 0" class="sf-count-pill">共 {{ total }} 个任务</span>
          <span v-if="runningCount !== null" class="table-secondary"
            >运行中 {{ runningCount }} 个</span
          >
          <span v-if="healthySources || sourceFaults" class="table-secondary">
            本页画面正常 {{ healthySources }} 路
            <strong v-if="sourceFaults" class="source-warning"
              >视频源异常 {{ sourceFaults }} 路</strong
            >
          </span>
        </template>
        <template #tools>
          <ElCheckbox
            v-if="viewMode === 'card' && rows.length"
            :model-value="checked.length === rows.length"
            :indeterminate="checked.length > 0 && checked.length < rows.length"
            class="card-select-all"
            @change="checked = $event ? rows.map((t) => t.id) : []"
            >本页全选</ElCheckbox
          >
          <div class="view-switch" role="group" aria-label="视图切换">
            <button
              type="button"
              class="view-switch__btn"
              :class="{ 'is-active': viewMode === 'card' }"
              aria-label="卡片视图"
              @click="setViewMode('card')"
            >
              <ElIcon><Grid /></ElIcon>
              <span>卡片</span>
            </button>
            <button
              type="button"
              class="view-switch__btn"
              :class="{ 'is-active': viewMode === 'table' }"
              aria-label="列表视图"
              @click="setViewMode('table')"
            >
              <ElIcon><List /></ElIcon>
              <span>列表</span>
            </button>
          </div>
          <ElButton v-if="!listError" :icon="Refresh" :loading="loading" @click="refresh"
            >刷新</ElButton
          >
        </template>

        <RequestError
          v-if="listError"
          :error="listError"
          action="加载任务列表"
          :advice="rows.length ? '未能更新任务，以下是上次加载的状态。' : undefined"
          @retry="refresh"
        />
        <div v-if="checked.length" class="selection-bar">
          <span class="selection-bar__text"
            >已选中 <strong>{{ checked.length }}</strong> 个任务</span
          >
          <div class="selection-bar__actions">
            <ElButton link size="small" @click="checked = []">清空选择</ElButton>
            <ElButton
              type="danger"
              plain
              size="small"
              :disabled="busy"
              @click="removeSelected(false)"
              >批量删除（{{ checked.length }}）</ElButton
            >
          </div>
        </div>

        <!-- Card Grid View (Default) -->
        <template v-if="viewMode === 'card'">
          <div
            v-if="initialCardLoading"
            class="task-card-grid"
            role="status"
            aria-label="正在加载任务"
          >
            <div v-for="n in 6" :key="n" class="task-card-skeleton" aria-hidden="true">
              <div class="skeleton-line skeleton-line--title" />
              <div class="skeleton-line skeleton-line--sub" />
              <div class="skeleton-pills"><span /><span /></div>
              <div class="skeleton-box" />
              <div class="skeleton-foot"><span /><span /></div>
            </div>
          </div>

          <div v-else-if="!rows.length && !listError" class="task-empty-wrap">
            <ElEmpty
              :image-size="68"
              :description="hasFilters ? '没有找到符合条件的任务' : '暂无算法任务'"
            >
              <ElButton v-if="hasFilters" @click="reset">清除筛选</ElButton>
            </ElEmpty>
          </div>

          <div v-else-if="rows.length" v-loading="loading" class="task-card-grid">
            <article
              v-for="row in displayRows"
              :key="row.id"
              class="task-card"
              :class="{
                'is-alert': actualStatusTag(row.actualState) === 'danger',
                'has-source-fault': row.source?.fault,
              }"
            >
              <header class="task-card__head">
                <div class="task-card__identity">
                  <div class="task-card__title-row">
                    <ElCheckbox
                      :aria-label="'选择' + row.name"
                      :model-value="checked.includes(row.id)"
                      @change="checkTask(row.id, $event === true)"
                    />
                    <span
                      class="state-dot"
                      :class="actualDotTone(row.source?.tone ?? actualStatusTag(row.actualState))"
                      aria-hidden="true"
                    />
                    <button
                      type="button"
                      class="task-card__title"
                      :title="row.name"
                      :aria-label="`${row.name} · 任务详情`"
                      :disabled="busy"
                      @click="inspect(row)"
                    >
                      {{ row.name }}
                    </button>
                  </div>
                  <div class="task-card__camera">
                    <ElIcon class="task-card__camera-icon"><VideoCamera /></ElIcon>
                    <span class="task-card__camera-name" :title="row.cameraName">
                      {{ row.cameraName }}
                    </span>
                    <ElTag
                      v-if="row.runMode === 'SHADOW'"
                      size="small"
                      type="info"
                      effect="plain"
                      class="shadow-pill"
                    >
                      试运行
                    </ElTag>
                  </div>
                </div>

                <ElTag
                  :type="row.source?.tone ?? actualStatusTag(row.actualState)"
                  effect="light"
                  size="small"
                  class="task-card__actual-tag"
                >
                  {{ row.source?.fault ? row.source.label : taskListStatus(row) }}
                </ElTag>
              </header>

              <div class="task-card__scenarios">
                <template v-if="row.scenarios?.length">
                  <span
                    v-for="(sceneName, idx) in row.scenarios.slice(0, 3)"
                    :key="idx"
                    class="scene-pill"
                    :title="sceneName"
                  >
                    {{ sceneName }}
                  </span>
                  <ElTooltip
                    v-if="row.scenarios.length > 3"
                    :content="row.scenarios.slice(3).join('、')"
                    placement="top"
                  >
                    <span class="scene-pill scene-pill--more">+{{ row.scenarios.length - 3 }}</span>
                  </ElTooltip>
                </template>
                <span v-else class="scene-empty">暂未绑定检测场景</span>
                <span
                  v-if="row.source"
                  class="table-secondary source-caption"
                  :class="{ 'source-warning': row.source.fault }"
                >
                  <template v-if="row.source.fault">
                    {{ taskListStatus(row) }} · 检测中断 {{ row.source.duration }}
                  </template>
                  <template v-else>
                    {{ row.source.label
                    }}<template v-if="row.source.duration">
                      · 上次中断 {{ row.source.duration }}</template
                    >
                  </template>
                </span>
              </div>

              <div v-if="pendingAction(row)" class="table-secondary">{{ pendingAction(row) }}</div>

              <footer class="task-card__foot">
                <TaskRowActions
                  :task="row"
                  :busy="busy"
                  :can-preview="canPreview(row)"
                  @toggle-run="act(row, $event)"
                  @edit="openEditor(row)"
                  @results="openResults(row)"
                  @preview="openTaskPreview(row)"
                />
              </footer>
            </article>
          </div>
        </template>

        <!-- Compact Table View -->
        <ElTable
          v-else-if="!listError || rows.length"
          v-loading="loading"
          :data="displayRows"
          row-key="id"
          class="tasks-table"
        >
          <template #empty>
            <ElEmpty
              :image-size="64"
              :description="hasFilters ? '没有找到符合条件的任务' : '暂无算法任务'"
            >
              <ElButton v-if="hasFilters" @click="reset">清除筛选</ElButton>
            </ElEmpty>
          </template>

          <ElTableColumn width="46">
            <template #header>
              <ElCheckbox
                :aria-label="'全选本页任务'"
                :disabled="!rows.length"
                :model-value="rows.length > 0 && checked.length === rows.length"
                :indeterminate="checked.length > 0 && checked.length < rows.length"
                @change="checked = $event ? rows.map((t) => t.id) : []"
              />
            </template>
            <template #default="{ row }"
              ><ElCheckbox
                :aria-label="'选择' + row.name"
                :model-value="checked.includes(row.id)"
                @change="checkTask(row.id, $event === true)" /></template
          ></ElTableColumn>
          <ElTableColumn label="任务与相机" min-width="160">
            <template #default="{ row }">
              <div class="task-name-cell">
                <div class="task-name-cell__top">
                  <button
                    type="button"
                    class="task-name-cell__link"
                    :title="row.name"
                    :aria-label="`${row.name} · 任务详情`"
                    :disabled="busy"
                    @click="inspect(row as Task)"
                  >
                    {{ row.name }}
                  </button>
                  <ElTag v-if="row.runMode === 'SHADOW'" size="small" type="info" effect="plain">
                    试运行
                  </ElTag>
                </div>
                <span class="table-secondary task-name-cell__camera" :title="row.cameraName">{{
                  row.cameraName
                }}</span>
              </div>
            </template>
          </ElTableColumn>

          <ElTableColumn label="运行状态" min-width="178">
            <template #default="{ row }">
              <div class="actual-state-cell">
                <ElTag
                  :type="
                    row.source?.tone === 'success' || !row.source
                      ? actualStatusTag(row.actualState)
                      : 'info'
                  "
                  effect="light"
                  size="small"
                  >{{ taskListStatus(row as Task) }}</ElTag
                >
                <span v-if="pendingAction(row as Task)" class="table-secondary">{{
                  pendingAction(row as Task)
                }}</span>
              </div>
            </template>
          </ElTableColumn>
          <ElTableColumn label="视频源与检测" min-width="158">
            <template #default="{ row }">
              <div v-if="row.source" class="actual-state-cell">
                <ElTag :type="row.source.tone" size="small">{{ row.source.label }}</ElTag>
                <span v-if="row.source.fault" class="table-secondary"
                  >检测中断 {{ row.source.duration }}</span
                >
                <span v-else-if="row.source.duration" class="table-secondary"
                  >上次中断 {{ row.source.duration }}</span
                >
              </div>
              <span v-else class="table-secondary">—</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="检测场景" min-width="112">
            <template #default="{ row }">
              <div v-if="row.scenarios?.length" class="table-scenarios">
                <span
                  v-for="(sceneName, idx) in row.scenarios.slice(0, 2)"
                  :title="sceneName"
                  :key="idx"
                  class="scene-pill"
                >
                  {{ sceneName }}
                </span>
                <ElTooltip
                  v-if="row.scenarios.length > 2"
                  :content="row.scenarios.slice(2).join('、')"
                  placement="top"
                >
                  <span class="scene-pill scene-pill--more">+{{ row.scenarios.length - 2 }}</span>
                </ElTooltip>
              </div>
              <span v-else class="table-secondary">—</span>
            </template>
          </ElTableColumn>

          <ElTableColumn label="操作" width="205" fixed="right" :resizable="false">
            <template #default="{ row }"
              ><TaskRowActions
                :task="row as Task"
                :busy="busy"
                :can-preview="canPreview(row as Task)"
                @toggle-run="act(row as Task, $event)"
                @edit="openEditor(row as Task)"
                @results="openResults(row as Task)"
                @preview="openTaskPreview(row as Task)"
              />
            </template>
          </ElTableColumn>
        </ElTable>

        <template v-if="!initialCardLoading && total > 0 && (!listError || rows.length)" #footer>
          <StandardPagination
            v-model:page="page"
            v-model:size="size"
            :total="total"
            :page-sizes="pageSizeOptions"
            @change="load()"
          />
        </template>
      </TablePanel>
    </div>

    <!-- Fullscreen Task Configuration Workbench -->
    <ElDialog
      v-if="edit"
      v-model="edit"
      fullscreen
      :show-close="false"
      :close-on-press-escape="false"
      :close-on-click-modal="false"
      destroy-on-close
      append-to-body
      class="task-workbench-dialog"
    >
      <TaskEditor
        :initial="initial"
        @cancel="
          () => {
            edit = false
            load()
          }
        "
        @done="finishEdit"
        @view-status="viewStatus"
      />
    </ElDialog>

    <!-- Task Detail & Diagnostics Drawer -->
    <TaskDetailDrawer
      v-if="detailMounted"
      v-model="detailOpen"
      :info="detailInfo"
      :loading="busy"
      :can-preview="detailInfo && canPreview(detailInfo.task)"
      :error="error ?? detailRefreshError"
      :uncertain-advice="
        uncertain?.advice ??
        (detailRefreshError && !error ? '任务状态更新失败，以下为上次读取的数据。' : undefined)
      "
      @refresh="detailInfo && inspect(detailInfo.task)"
      @edit="(t) => openEditor(t)"
      @toggle-run="(t, op) => act(t, op)"
      @remove="act($event, 'delete')"
      @open-results="(t) => openResults(t)"
      @preview="openTaskPreview"
    />

    <!-- Detection Results Drawer -->
    <TaskResultsDrawer
      v-if="resultsMounted"
      v-model="resultsOpen"
      :task-id="resultsTask?.id"
      :task-name="resultsTask?.name"
      @show-all="resultsTask = null"
    />
    <TaskLivePreview
      v-if="liveTask"
      :task="liveTask"
      :can-view-original="!!previewPath"
      @close="liveTask = undefined"
      @original="
        (task) => {
          liveTask = undefined
          detailOpen = false
          openCameraPreview(task)
        }
      "
    />
  </div>
</template>

<style scoped>
.task-browser {
  display: grid;
  grid-template-columns: minmax(190px, 240px) minmax(0, 1fr);
  align-items: start;
  gap: 14px;
}

.task-table-panel {
  container-type: inline-size;
  padding-inline: 12px;
}

.task-scope {
  min-width: 0;
}
.scope-toggle,
.scope-current {
  display: none;
}
@media (max-width: 1279px) {
  .task-scope {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }
  .task-scope .scope-toggle {
    display: inline-flex;
  }
  .scope-current {
    display: block;
    flex: 1;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    color: var(--sf-text-secondary);
  }
  .task-scope :deep(.scope-tree) {
    width: 100%;
  }
  .task-scope:not(.is-open) :deep(.scope-tree) {
    display: none;
  }
  .task-browser {
    grid-template-columns: minmax(0, 1fr);
  }
  .task-browser :deep(.scope-items) {
    max-height: 240px;
  }
}

.tasks-filter {
  gap: 10px 14px;
}

.task-filter-input {
  width: 168px;
}

.task-filter-select {
  width: 118px;
}

.task-filter-select--wide {
  width: 136px;
}

.cleanup-banner {
  margin-bottom: 14px;
}

.cleanup-banner__row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.batch-result-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 6px;
}

.batch-result-item {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: var(--sf-fs-sub);
}

.batch-result-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 8px;
}

.card-select-all {
  margin-right: 4px;
}

.selection-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
  padding: 8px 14px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-primary-soft);
  border: 1px solid var(--sf-primary-border);
}

.selection-bar__text {
  font-size: var(--sf-fs-sub);
  color: var(--sf-primary-active);
}

.selection-bar__actions {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.view-switch {
  display: inline-flex;
  align-items: center;
  padding: 2px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-muted);
  border: 1px solid var(--sf-border);
}

.view-switch__btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color 0.15s ease,
    color 0.15s ease,
    box-shadow 0.15s ease;
}

.view-switch__btn:hover {
  color: var(--sf-text-primary);
}

.view-switch__btn.is-active {
  background: var(--sf-surface);
  color: var(--sf-text-primary);
  box-shadow: var(--sf-shadow-xs);
}

/* Card Grid */
.task-card-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  min-height: 120px;
}

@container (max-width: 840px) {
  .task-card-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@container (max-width: 560px) {
  .task-card-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

.task-empty-wrap {
  padding: 28px 0 36px;
}

.task-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 12px;
  border-radius: var(--sf-radius-lg);
  background: var(--sf-surface);
  border: 1px solid var(--sf-border);
  transition:
    border-color 0.18s ease,
    box-shadow 0.18s ease;
}

.task-card:hover {
  border-color: var(--sf-border-strong);
  box-shadow: var(--sf-shadow-sm);
}

.task-card.is-alert {
  border-color: var(--sf-danger-border);
}
.task-card.has-source-fault {
  border-color: var(--sf-warning);
}
.source-caption {
  margin-left: auto;
}
.source-warning {
  color: var(--sf-warning);
  font-weight: 600;
}

.task-card__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.task-card__identity {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
  flex: 1;
}

.task-card__title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.state-dot {
  width: 8px;
  height: 8px;
  border-radius: 999px;
  flex-shrink: 0;
  background: var(--sf-text-muted);
}

.state-dot.is-success {
  background: var(--sf-success);
  box-shadow: 0 0 0 3px var(--sf-success-soft);
}

.state-dot.is-warning {
  background: var(--sf-warning);
  box-shadow: 0 0 0 3px var(--sf-warning-soft);
}

.state-dot.is-danger {
  background: var(--sf-danger);
  box-shadow: 0 0 0 3px var(--sf-danger-soft);
}

.task-card__title {
  flex: 1;
  min-width: 0;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--sf-primary);
  font-size: 15px;
  font-weight: 600;
  text-align: left;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.task-card__title:hover:not(:disabled),
.task-card__title:focus-visible {
  text-decoration: underline;
}

.task-card__camera {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-secondary);
}

.task-card__camera-icon {
  flex-shrink: 0;
  color: var(--sf-text-muted);
}

.task-card__camera-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.shadow-pill {
  flex-shrink: 0;
}

.task-card__actual-tag {
  flex-shrink: 0;
}

.task-card__scenarios {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  min-height: 24px;
}

.scene-pill {
  display: inline-flex;
  align-items: center;
  max-width: 140px;
  height: 24px;
  padding: 0 9px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-caption);
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.scene-pill--more {
  color: var(--sf-text-secondary);
  background: var(--sf-surface-muted);
  cursor: default;
}

.scene-empty {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-muted);
}

.task-card__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px solid var(--sf-border-light);
}

/* Card Loading Skeleton */
.task-card-skeleton {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px;
  border-radius: var(--sf-radius-lg);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface);
}

.skeleton-line,
.skeleton-box,
.skeleton-pills span,
.skeleton-foot span {
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface-muted);
  animation: task-skeleton-pulse 1.5s ease-in-out infinite alternate;
}

.skeleton-line--title {
  width: 62%;
  height: 18px;
}

.skeleton-line--sub {
  width: 44%;
  height: 14px;
}

.skeleton-pills {
  display: flex;
  gap: 6px;
}

.skeleton-pills span {
  width: 68px;
  height: 22px;
  border-radius: var(--sf-radius-pill);
}

.skeleton-box {
  height: 82px;
  border-radius: var(--sf-radius-md);
}

.skeleton-foot {
  display: flex;
  justify-content: space-between;
  padding-top: 10px;
  border-top: 1px solid var(--sf-border-light);
}

.skeleton-foot span:first-child {
  width: 64px;
  height: 26px;
}

.skeleton-foot span:last-child {
  width: 112px;
  height: 20px;
}

@keyframes task-skeleton-pulse {
  to {
    opacity: 0.45;
  }
}

/* Compact List View */
.tasks-table {
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-md);
  overflow: hidden;
}

@media (681px <= width <= 1024px) {
  /* Keep task actions visible when the other columns need horizontal scrolling. */
  .tasks-table
    :deep(:is(.el-table__header-wrapper, .el-table__body-wrapper) .el-table-fixed-column--right) {
    position: sticky !important;
  }
}

.task-name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.task-name-cell__top {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.task-name-cell__camera,
.task-name-cell__link {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.task-name-cell__link {
  padding: 0;
  border: 0;
  background: transparent;
  font-weight: 500;
  color: var(--sf-text-primary);
  text-align: left;
  cursor: pointer;
}

.task-name-cell__link:hover {
  color: var(--sf-primary);
}

.table-scenarios {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.actual-state-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
}
.actual-state-cell :deep(.el-tag),
.task-card__actual-tag {
  white-space: normal;
  height: auto;
  line-height: 1.45;
  max-width: 100%;
}
.task-card__actual-tag {
  max-width: 50%;
}
.table-scenarios .scene-pill {
  display: block;
  max-width: 100%;
  line-height: 22px;
}

@media (max-width: 680px) {
  .task-filter-input,
  .task-filter-select,
  .task-filter-select--wide {
    width: 100%;
  }
}
</style>

<style>
.el-overlay-dialog:has(> .task-workbench-dialog) {
  overflow: hidden;
}

.el-dialog.is-fullscreen.task-workbench-dialog {
  width: 100vw;
  max-width: 100vw;
  height: 100dvh;
  max-height: 100dvh;
  margin: 0;
  padding: 0;
  border-radius: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.el-dialog.is-fullscreen.task-workbench-dialog > .el-dialog__header {
  display: none;
}

.el-dialog.is-fullscreen.task-workbench-dialog > .el-dialog__body {
  flex: 1 1 0;
  height: 0;
  min-height: 0;
  padding: 0;
  overflow: hidden;
}

.el-popover.task-channel-tree-popover {
  padding: 12px;
  border-radius: var(--sf-radius-lg);
  box-shadow: var(--sf-shadow-md);
}
</style>

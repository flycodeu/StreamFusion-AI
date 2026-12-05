<script setup lang="ts">
/* global setInterval, clearInterval, document, window */
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElCheckbox,
  ElDialog,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElFormItem,
  ElIcon,
  ElInput,
  ElMessageBox,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  ElTooltip,
  vLoading,
} from 'element-plus'
import {
  ArrowDown,
  Document,
  Grid,
  List,
  Plus,
  Refresh,
  VideoCamera,
  VideoPause,
  VideoPlay,
  WarningFilled,
} from '@element-plus/icons-vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import TableActions from '../../../components/table/TableActions.vue'
import TablePanel from '../../../components/table/TablePanel.vue'
import FilterBar from '../../../components/ui/FilterBar.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { formatDateTime } from '../../../utils/dateTime'
import * as api from './api/api'
import { ApiRequestError } from '../../../lib/http/error'
import {
  actualStatusTag,
  desiredStatusTag,
  formatResolution,
  scheduleModeLabel,
  statusLabel,
  type NodeOption,
  type Receipt,
  type Run,
  type Task,
} from './model'
import type { PublishedVersion, TaskDetailPayload } from './TaskDetailDrawer.vue'

const TaskDetailDrawer = defineAsyncComponent(() => import('./TaskDetailDrawer.vue'))
const TaskEditor = defineAsyncComponent(() => import('./TaskEditor.vue'))
const TaskResultsDrawer = defineAsyncComponent(() => import('./TaskResultsDrawer.vue'))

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

const desiredOptions = ['DRAFT', 'RUNNING', 'STOPPED']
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
const rows = ref<Task[]>([])
const keyword = ref('')
const camera = ref('')
const scenario = ref('')
const desired = ref('')
const actual = ref('')
const filters = ref<Record<string, string>>({})

const error = ref<unknown>()
const busy = ref(false)
const edit = ref(false)
const copyMode = ref(false)
const initial = ref<TaskDetailPayload>()

const detailOpen = ref(false)
const detailMounted = ref(false)
const detailInfo = ref<TaskDetailPayload>()
const detailRuns = ref<Run[]>([])
const detailVersions = ref<PublishedVersion[]>([])
const detailNodes = ref<NodeOption[]>([])

const resultsOpen = ref(false)
const resultsMounted = ref(false)
const resultsTask = ref<{ id: string; name: string } | null>(null)

const removed = ref<Receipt | null>(null)
const cleanupTip = ref('')

const write = api.writer()
const { run, loading, captureScope, error: listError } = useAsyncLoader()

const hasFilters = computed(() => Object.keys(filters.value).length > 0)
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
      desired: desired.value,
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
  desired.value = ''
  actual.value = ''
  search()
}

async function load() {
  await run(
    () => api.tasks({ ...filters.value, page: page.value, size: size.value }),
    (result) => {
      rows.value = result.items
      checked.value = checked.value.filter((id) => result.items.some((t) => t.id === id))
      total.value = result.total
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
  try {
    await fn()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') error.value = e
  } finally {
    busy.value = false
  }
}

async function openEditor(t?: Task, duplicate = false) {
  await perform(async () => {
    initial.value = t ? await api.detail(t.id) : undefined
    copyMode.value = duplicate
    detailOpen.value = false
    edit.value = true
  })
}

async function inspect(t: Task) {
  await perform(async () => {
    const [d, r, v, n] = await Promise.all([
      api.detail(t.id),
      api.runs(t.id),
      api.versions(t.id),
      detailNodes.value.length ? Promise.resolve(detailNodes.value) : api.nodes().catch(() => []),
    ])
    detailInfo.value = d
    detailRuns.value = r
    detailVersions.value = v
    detailNodes.value = n
    detailMounted.value = true
    detailOpen.value = true
  })
}

async function act(t: Task, op: 'start' | 'stop' | 'delete') {
  await perform(async () => {
    if (op === 'delete') {
      await ElMessageBox.confirm(
        `删除「${t.name}」后将停止分析并移出列表，历史检测结果会继续保留。`,
        '删除任务',
        { confirmButtonText: '确认删除', cancelButtonText: '取消', type: 'warning' },
      )
      removed.value = await write('/' + t.id, 'DELETE', undefined, t.version)
      cleanupTip.value = ''
      if (detailInfo.value?.task.id === t.id) {
        detailOpen.value = false
        detailInfo.value = undefined
      }
    } else {
      await write('/' + t.id + '/' + op, 'POST', { version: t.version })
      if (detailOpen.value && detailInfo.value?.task.id === t.id) {
        const [d, r, v] = await Promise.all([api.detail(t.id), api.runs(t.id), api.versions(t.id)])
        detailInfo.value = d
        detailRuns.value = r
        detailVersions.value = v
      }
    }
    await load()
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
      changed.push(latest.name + '（版本 ' + latest.version + '）')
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
        item.failure = e instanceof Error ? e.message : '删除失败'
      }
    }
    checked.value = []
    await load()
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
    cleanupTip.value = `最新停机确认状态：${statusLabel(op.cleanupState)}`
  })
}

function openResults(t?: Task) {
  resultsTask.value = t ? { id: t.id, name: t.name } : null
  resultsMounted.value = true
  resultsOpen.value = true
}

function handleMoreCommand(t: Task, cmd: string) {
  if (cmd === 'copy') void openEditor(t, true)
  else if (cmd === 'results') openResults(t)
  else if (cmd === 'delete') void act(t, 'delete')
}

function needsSync(row: Task): boolean {
  return row.publishedVersion !== '0' && row.appliedVersion !== row.publishedVersion
}

function actualDotTone(state: string): string {
  const tone = actualStatusTag(state)
  if (tone === 'success') return 'is-success'
  if (tone === 'warning') return 'is-warning'
  if (tone === 'danger') return 'is-danger'
  return 'is-muted'
}

function hasStateMismatch(row: Task): boolean {
  if (row.desiredState === 'RUNNING' && row.actualState !== 'RUNNING') return true
  if (row.desiredState === 'STOPPED' && row.actualState !== 'STOPPED') return true
  return false
}

let timer: ReturnType<typeof setInterval> | undefined

onMounted(() => {
  void load()
  timer = setInterval(() => {
    if (
      !document.hidden &&
      !busy.value &&
      !loading.value &&
      !edit.value &&
      !detailOpen.value &&
      !resultsOpen.value &&
      rows.value.some((t) => t.desiredState === 'RUNNING' || t.actualState === 'STOPPING')
    ) {
      void load()
    }
  }, 10000)
})

onBeforeUnmount(() => clearInterval(timer))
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
      <ElFormItem label="期望状态">
        <ElSelect v-model="desired" clearable placeholder="全部" class="task-filter-select">
          <ElOption v-for="v in desiredOptions" :key="v" :value="v" :label="statusLabel(v)" />
        </ElSelect>
      </ElFormItem>
      <ElFormItem label="实际状态">
        <ElSelect
          v-model="actual"
          clearable
          placeholder="全部"
          class="task-filter-select task-filter-select--wide"
        >
          <ElOption v-for="v in actualOptions" :key="v" :value="v" :label="statusLabel(v)" />
        </ElSelect>
      </ElFormItem>
    </FilterBar>

    <RequestError :error="error || listError" />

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
          <span>
            已提交删除任务 <strong class="sf-mono">{{ removed.taskId }}</strong
            >，当前清理状态：
          </span>
          <ElTag :type="actualStatusTag(removed.actualState)" size="small" effect="plain">
            {{ statusLabel(removed.actualState) }}
          </ElTag>
          <span class="table-secondary sf-mono">操作 ID {{ removed.operationId }}</span>
          <span v-if="cleanupTip" class="table-secondary">{{ cleanupTip }}</span>
          <ElButton size="small" :loading="busy" @click="refreshCleanup">刷新停机状态</ElButton>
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
            {{ item.receipt ? statusLabel(item.receipt.actualState) : item.failure || '正在删除' }}
          </ElTag>
        </div>
      </div>
      <div class="batch-result-actions">
        <ElButton link type="primary" :disabled="busy" @click="refreshBatch">刷新停机状态</ElButton>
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
    <TablePanel :initial-loading="viewMode === 'table' && initialCardLoading">
      <template #actions>
        <ElButton type="primary" :icon="Plus" @click="openEditor()">新增任务</ElButton>
        <ElButton :icon="Document" @click="openResults()">检测结果</ElButton>
        <span v-if="total > 0" class="sf-count-pill">共 {{ total }} 个任务</span>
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
        <ElButton :icon="Refresh" :loading="loading" @click="load">刷新</ElButton>
      </template>

      <div v-if="checked.length" class="selection-bar">
        <span class="selection-bar__text"
          >已选中 <strong>{{ checked.length }}</strong> 个任务</span
        >
        <div class="selection-bar__actions">
          <ElButton link size="small" @click="checked = []">清空选择</ElButton>
          <ElButton type="danger" plain size="small" :disabled="busy" @click="removeSelected(false)"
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

        <div v-else-if="!rows.length" class="task-empty-wrap">
          <ElEmpty
            :image-size="68"
            :description="
              listError
                ? '任务列表加载失败'
                : hasFilters
                  ? '没有找到符合条件的任务'
                  : '暂无算法任务'
            "
          >
            <ElButton v-if="listError" @click="load">重新加载</ElButton>
            <ElButton v-else-if="hasFilters" @click="reset">清除筛选</ElButton>
            <ElButton v-else type="primary" :icon="Plus" @click="openEditor()">新增任务</ElButton>
          </ElEmpty>
        </div>

        <div v-else v-loading="loading" class="task-card-grid">
          <article
            v-for="row in rows"
            :key="row.id"
            class="task-card"
            :class="{ 'is-alert': actualStatusTag(row.actualState) === 'danger' }"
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
                    :class="actualDotTone(row.actualState)"
                    aria-hidden="true"
                  />
                  <button
                    type="button"
                    class="task-card__title"
                    :title="row.name"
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
                :type="actualStatusTag(row.actualState)"
                effect="light"
                size="small"
                class="task-card__actual-tag"
              >
                {{ statusLabel(row.actualState) }}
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
            </div>

            <div class="task-card__meta">
              <div class="meta-cell meta-cell--full">
                <span class="meta-cell__label">期望 → 实际状态</span>
                <div class="meta-cell__state-compare">
                  <ElTag :type="desiredStatusTag(row.desiredState)" effect="plain" size="small">
                    {{ statusLabel(row.desiredState) }}
                  </ElTag>
                  <span class="state-arrow" aria-hidden="true">→</span>
                  <ElTag :type="actualStatusTag(row.actualState)" effect="light" size="small">
                    {{ statusLabel(row.actualState) }}
                  </ElTag>
                  <ElTag
                    v-if="hasStateMismatch(row)"
                    size="small"
                    :type="actualStatusTag(row.actualState) === 'danger' ? 'danger' : 'warning'"
                    effect="plain"
                  >
                    {{ actualStatusTag(row.actualState) === 'danger' ? '状态异常' : '同步中' }}
                  </ElTag>
                </div>
              </div>

              <div class="meta-cell">
                <span class="meta-cell__label">版本同步</span>
                <div class="meta-cell__value meta-cell__version">
                  <span class="sf-mono">
                    {{ row.publishedVersion === '0' ? '未发布' : 'v' + row.publishedVersion }}
                    /
                    {{ row.appliedVersion ? 'v' + row.appliedVersion : '—' }}
                  </span>
                  <ElTag v-if="needsSync(row)" size="small" type="warning" effect="plain">
                    待同步
                  </ElTag>
                </div>
              </div>

              <div class="meta-cell">
                <span class="meta-cell__label">策略 / 分辨率</span>
                <span class="meta-cell__value meta-cell__ellipsis">
                  {{ scheduleModeLabel(row.scheduleMode) }} ·
                  {{ formatResolution(row.inferenceResolution) }}
                </span>
              </div>

              <div class="meta-cell meta-cell--full meta-cell--inline">
                <span class="meta-cell__label">最近汇报</span>
                <span class="meta-cell__value meta-cell__time">
                  {{ row.observedAt ? formatDateTime(row.observedAt) : '暂无汇报' }}
                </span>
              </div>
            </div>

            <div v-if="row.reason" class="task-card__reason" :title="row.reason">
              <ElIcon class="task-card__reason-icon"><WarningFilled /></ElIcon>
              <span class="task-card__reason-text">{{ row.reason }}</span>
            </div>

            <footer class="task-card__foot">
              <div class="task-card__foot-left">
                <ElButton
                  v-if="row.desiredState === 'RUNNING'"
                  size="small"
                  type="warning"
                  plain
                  :icon="VideoPause"
                  :disabled="busy"
                  @click="act(row, 'stop')"
                >
                  停止
                </ElButton>
                <ElButton
                  v-else-if="row.publishedVersion !== '0'"
                  size="small"
                  type="success"
                  plain
                  :icon="VideoPlay"
                  :disabled="busy"
                  @click="act(row, 'start')"
                >
                  启动
                </ElButton>
                <span v-else class="draft-hint">草稿待发布</span>
              </div>

              <div class="task-card__foot-right">
                <ElButton link type="primary" :disabled="busy" @click="openEditor(row)">
                  编辑
                </ElButton>
                <ElButton link :disabled="busy" @click="inspect(row)">详情</ElButton>
                <ElDropdown trigger="click" @command="(cmd: string) => handleMoreCommand(row, cmd)">
                  <ElButton link class="more-action-btn">
                    更多
                    <ElIcon class="more-action-icon"><ArrowDown /></ElIcon>
                  </ElButton>
                  <template #dropdown>
                    <ElDropdownMenu>
                      <ElDropdownItem command="copy">复制新建</ElDropdownItem>
                      <ElDropdownItem command="results">查看检测结果</ElDropdownItem>
                      <ElDropdownItem command="delete" divided class="danger-menu-item">
                        删除任务
                      </ElDropdownItem>
                    </ElDropdownMenu>
                  </template>
                </ElDropdown>
              </div>
            </footer>
          </article>
        </div>
      </template>

      <!-- Compact Table View -->
      <ElTable v-else v-loading="loading" :data="rows" row-key="id" class="tasks-table">
        <template #empty>
          <ElEmpty
            :image-size="64"
            :description="
              listError
                ? '任务列表加载失败'
                : hasFilters
                  ? '没有找到符合条件的任务'
                  : '暂无算法任务'
            "
          >
            <ElButton v-if="listError" @click="load">重新加载</ElButton>
            <ElButton v-else-if="hasFilters" @click="reset">清除筛选</ElButton>
            <ElButton v-else type="primary" :icon="Plus" @click="openEditor()">新增任务</ElButton>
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
        <ElTableColumn label="任务名称" min-width="200">
          <template #default="{ row }">
            <div class="task-name-cell">
              <div class="task-name-cell__top">
                <button type="button" class="task-name-cell__link" @click="inspect(row as Task)">
                  {{ row.name }}
                </button>
                <ElTag v-if="row.runMode === 'SHADOW'" size="small" type="info" effect="plain">
                  试运行
                </ElTag>
              </div>
              <span class="table-secondary sf-mono">ID {{ row.id }}</span>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="监控通道" min-width="155">
          <template #default="{ row }">
            <div class="task-name-cell">
              <span>{{ row.cameraName }}</span>
              <span class="table-secondary sf-mono">{{ row.cameraId }}</span>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="检测场景" min-width="175">
          <template #default="{ row }">
            <div v-if="row.scenarios?.length" class="table-scenarios">
              <span
                v-for="(sceneName, idx) in row.scenarios.slice(0, 2)"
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

        <ElTableColumn label="策略 / 分辨率" min-width="150">
          <template #default="{ row }">
            <div class="task-name-cell">
              <span>{{ scheduleModeLabel(row.scheduleMode) }}</span>
              <span class="table-secondary sf-mono">
                {{ formatResolution(row.inferenceResolution) }}
              </span>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="期望状态" width="100">
          <template #default="{ row }">
            <ElTag :type="desiredStatusTag(row.desiredState)" effect="plain" size="small">
              {{ statusLabel(row.desiredState) }}
            </ElTag>
          </template>
        </ElTableColumn>

        <ElTableColumn label="实际状态" min-width="135">
          <template #default="{ row }">
            <div class="actual-state-cell">
              <ElTag :type="actualStatusTag(row.actualState)" effect="light" size="small">
                {{ statusLabel(row.actualState) }}
              </ElTag>
              <ElTooltip v-if="row.reason" :content="row.reason" placement="top">
                <ElIcon class="reason-icon"><WarningFilled /></ElIcon>
              </ElTooltip>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="版本同步" min-width="135">
          <template #default="{ row }">
            <div class="version-cell">
              <span class="sf-mono">
                {{ row.publishedVersion === '0' ? '未发布' : 'v' + row.publishedVersion }}
                /
                {{ row.appliedVersion ? 'v' + row.appliedVersion : '—' }}
              </span>
              <ElTag v-if="needsSync(row as Task)" size="small" type="warning" effect="plain">
                待同步
              </ElTag>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="最近汇报" min-width="155">
          <template #default="{ row }">
            {{ row.observedAt ? formatDateTime(row.observedAt) : '—' }}
          </template>
        </ElTableColumn>

        <ElTableColumn
          label="操作"
          min-width="215"
          class-name="table-actions-column"
          :resizable="false"
        >
          <template #default="{ row }">
            <TableActions compact>
              <ElButton
                v-if="row.desiredState === 'RUNNING'"
                link
                type="warning"
                :disabled="busy"
                @click="act(row as Task, 'stop')"
              >
                停止
              </ElButton>
              <ElButton
                v-else-if="row.publishedVersion !== '0'"
                link
                type="success"
                :disabled="busy"
                @click="act(row as Task, 'start')"
              >
                启动
              </ElButton>
              <ElButton link type="primary" :disabled="busy" @click="openEditor(row as Task)">
                编辑
              </ElButton>
              <ElButton link :disabled="busy" @click="inspect(row as Task)">详情</ElButton>

              <ElDropdown
                trigger="click"
                @command="(cmd: string) => handleMoreCommand(row as Task, cmd)"
              >
                <ElButton link class="more-action-btn">
                  更多
                  <ElIcon class="more-action-icon"><ArrowDown /></ElIcon>
                </ElButton>
                <template #dropdown>
                  <ElDropdownMenu>
                    <ElDropdownItem command="copy">复制新建</ElDropdownItem>
                    <ElDropdownItem command="results">查看检测结果</ElDropdownItem>
                    <ElDropdownItem command="delete" divided class="danger-menu-item">
                      删除任务
                    </ElDropdownItem>
                  </ElDropdownMenu>
                </template>
              </ElDropdown>
            </TableActions>
          </template>
        </ElTableColumn>
      </ElTable>

      <template #footer>
        <StandardPagination
          v-model:page="page"
          v-model:size="size"
          :total="total"
          :page-sizes="pageSizeOptions"
          @change="load"
        />
      </template>
    </TablePanel>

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
        :copy="copyMode"
        @cancel="
          () => {
            edit = false
            load()
          }
        "
        @done="
          () => {
            edit = false
            load()
          }
        "
      />
    </ElDialog>

    <!-- Task Detail & Diagnostics Drawer -->
    <TaskDetailDrawer
      v-if="detailMounted"
      v-model="detailOpen"
      :info="detailInfo"
      :runs="detailRuns"
      :versions="detailVersions"
      :nodes="detailNodes"
      :loading="busy"
      :error="error"
      @refresh="detailInfo && inspect(detailInfo.task)"
      @edit="(t) => openEditor(t)"
      @toggle-run="(t, op) => act(t, op)"
      @open-results="(t) => openResults(t)"
    />

    <!-- Detection Results Drawer -->
    <TaskResultsDrawer
      v-if="resultsMounted"
      v-model="resultsOpen"
      :task-id="resultsTask?.id"
      :task-name="resultsTask?.name"
      @show-all="resultsTask = null"
    />
  </div>
</template>

<style scoped>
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
  grid-template-columns: repeat(auto-fill, minmax(344px, 1fr));
  gap: 16px;
  min-height: 120px;
}

.task-empty-wrap {
  padding: 28px 0 36px;
}

.task-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px;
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
  color: var(--sf-text-primary);
  font-size: 15px;
  font-weight: 600;
  text-align: left;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.task-card__title:hover {
  color: var(--sf-primary);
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

.task-card__meta {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 12px;
  padding: 11px 12px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border-light);
}

.meta-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  min-width: 0;
}

.meta-cell--full {
  grid-column: 1 / -1;
}

.meta-cell--inline {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
  padding-top: 6px;
  border-top: 1px dashed var(--sf-border);
}

.meta-cell__state-compare {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.state-arrow {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-muted);
}

.meta-cell__label {
  font-size: 11px;
  color: var(--sf-text-muted);
  line-height: 1.2;
}

.meta-cell__value {
  max-width: 100%;
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-primary);
  font-weight: 500;
  line-height: 1.4;
}

.meta-cell__version {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.meta-cell__ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta-cell__time {
  font-variant-numeric: tabular-nums;
  color: var(--sf-text-regular);
  font-weight: 400;
}

.task-card__reason {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 10px;
  border-radius: var(--sf-radius-sm);
  background: var(--sf-warning-soft);
  border: 1px solid var(--sf-warning-border);
  color: var(--sf-warning);
  font-size: var(--sf-fs-caption);
  line-height: 1.4;
}

.task-card.is-alert .task-card__reason {
  background: var(--sf-danger-soft);
  border-color: var(--sf-danger-border);
  color: var(--sf-danger);
}

.task-card__reason-icon {
  flex-shrink: 0;
  font-size: 14px;
}

.task-card__reason-text {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.task-card__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--sf-border-light);
}

.task-card__foot-left {
  display: inline-flex;
  align-items: center;
}

.draft-hint {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-muted);
}

.task-card__foot-right {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.task-card__foot-right :deep(.el-button + .el-button) {
  margin-left: 0;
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

.actual-state-cell,
.version-cell {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.reason-icon {
  color: var(--sf-warning);
  font-size: 16px;
  cursor: help;
}

.more-action-btn {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}

.more-action-icon {
  font-size: 12px;
}

:deep(.danger-menu-item) {
  color: var(--sf-danger);
}

@media (max-width: 680px) {
  .task-filter-input,
  .task-filter-select,
  .task-filter-select--wide {
    width: 100%;
  }

  .task-card-grid {
    grid-template-columns: minmax(0, 1fr);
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

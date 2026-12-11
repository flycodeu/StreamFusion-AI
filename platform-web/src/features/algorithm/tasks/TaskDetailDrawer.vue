<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElDrawer,
  ElEmpty,
  ElMessage,
  ElSkeleton,
  ElTabPane,
  ElTable,
  ElTableColumn,
  ElTabs,
  ElTag,
} from 'element-plus'
import {
  Document,
  Edit,
  Refresh,
  VideoCamera,
  VideoPause,
  VideoPlay,
} from '@element-plus/icons-vue'
import { formatExtraValue, formatHitRule, numericParameters, resolveDefaults } from '../parameters'
import JsonInspector from '../../../components/feedback/JsonInspector.vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { formatDateTime } from '../../../utils/dateTime'
import * as api from './api/api'
import {
  actualStatusTag,
  desiredStatusTag,
  formatResolution,
  samplingSummary,
  scheduleSummary,
  statusLabel,
  type Binding,
  type Draft,
  type NodeOption,
  type Run,
  type Scene,
  type Task,
} from './model'

export interface TaskDetailPayload {
  task: Task
  draft: Draft
  scenes: Scene[]
}

const props = defineProps<{
  modelValue: boolean
  info?: TaskDetailPayload
  loading?: boolean
  previewLabel?: string
  error?: unknown
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  refresh: []
  edit: [task: Task]
  toggleRun: [task: Task, op: 'start' | 'stop']
  remove: [task: Task]
  openResults: [task: Task]
  preview: [task: Task]
}>()

const activeTab = ref<'config' | 'advanced'>('config')
const selectedVersion = ref<string>('')
const diagnostics = shallowRef<{
  runs: Run[]
  versions: Awaited<ReturnType<typeof api.versions>>
}>()
const nodes = shallowRef<NodeOption[]>([])
const { run: load, loading: advancedLoading, error: advancedError } = useAsyncLoader()
let requestedFor: TaskDetailPayload | undefined

const nodeMap = computed(() => Object.fromEntries(nodes.value.map((n) => [n.id, n.name])))
const versions = computed(() => diagnostics.value?.versions ?? [])

const sceneMap = computed(() =>
  Object.fromEntries((props.info?.scenes ?? []).map((s) => [s.id, s])),
)

const activeVersionObj = computed(
  () =>
    versions.value.find((v) => v.taskVersion === selectedVersion.value) ??
    versions.value[0] ??
    null,
)

const hasPendingSync = computed(() => {
  const t = props.info?.task
  if (!t || t.publishedVersion === '0') return false
  return t.appliedVersion !== t.publishedVersion
})

watch(
  versions,
  (list) => {
    selectedVersion.value = list[0]?.taskVersion ?? ''
  },
  { immediate: true },
)

watch([() => props.modelValue, () => props.info?.task.id], () => {
  activeTab.value = 'config'
  requestedFor = undefined
  diagnostics.value = undefined
})

watch([activeTab, () => props.info], ([tab, info]) => {
  if (tab === 'advanced' && info !== requestedFor) void loadAdvanced()
})

async function loadAdvanced() {
  const info = props.info
  if (!props.modelValue || !info) return
  requestedFor = info
  diagnostics.value = undefined
  await load(
    () =>
      Promise.all([
        api.runs(info.task.id),
        api.versions(info.task.id),
        nodes.value.length ? Promise.resolve(nodes.value) : api.nodes().catch(() => []),
      ]),
    ([runs, versions, options]) => {
      if (!props.modelValue || requestedFor !== info || props.info !== info) return
      diagnostics.value = { runs, versions }
      nodes.value = options
    },
  )
}

function regionHit(row: Binding) {
  const defaults = resolveDefaults(sceneMap.value[row.scenarioId]?.defaults)
  const rule = row.hitRule ?? defaults.hitRule
  const fraction = rule === 'OVERLAP' ? (row.overlapFraction ?? defaults.overlapFraction) : null
  return {
    text: formatHitRule(rule, fraction),
    overridden: row.hitRule != null,
  }
}

function numericDetail(row: Binding, key: (typeof numericParameters)[number]['key']) {
  const defaults = resolveDefaults(sceneMap.value[row.scenarioId]?.defaults)
  const value = row[key] ?? defaults[key]
  const text = value == null ? '—' : key === 'confidence' ? value.toFixed(2) : `${value}s`
  return { text, overridden: row[key] != null }
}

function regionSummary(mode: string, count: number): string {
  if (mode === 'INHERIT') return '共用区域'
  if (mode === 'FULL') return '全画面'
  return `单独画区（${count} 个）`
}

function extraAndAdvancedSummary(row: Binding): string[] {
  const tags: string[] = []
  const defs = sceneMap.value[row.scenarioId]?.defaults?.extras ?? []
  const defMap = new Map(defs.map((d) => [d.key, d]))
  for (const [key, val] of Object.entries(row.extraOverrides ?? {})) {
    const def = defMap.get(key)
    const label = def?.label || key
    const text = def ? formatExtraValue(def.type, val) : String(val)
    tags.push(`${label}：${text}`)
  }
  if (row.trackFps !== 1) tags.push(`跟踪 ${row.trackFps} FPS`)
  if (row.sampling) tags.push(`独立抽帧 (${samplingSummary(row.sampling)})`)
  if (row.evidence) tags.push('独立取证')
  return tags
}

async function copyText(text: string) {
  try {
    await globalThis.navigator.clipboard.writeText(text)
    ElMessage.success('已复制到剪贴板')
  } catch {
    ElMessage.error('复制失败，请检查浏览器剪贴板权限')
  }
}
</script>

<template>
  <ElDrawer
    :model-value="modelValue"
    class="management-drawer"
    :title="info ? `${info.task.name} · 任务详情` : '任务详情'"
    size="min(880px, 96vw)"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="info" class="detail-body">
      <!-- Top Summary Card -->
      <section class="summary-card">
        <div class="summary-card__top">
          <div class="summary-card__identity">
            <h3>{{ info.task.name }}</h3>
            <div class="summary-card__meta">
              <span>{{ info.task.cameraName }}</span>
            </div>
          </div>

          <div class="summary-card__actions">
            <ElButton size="small" :icon="Refresh" :loading="loading" @click="emit('refresh')">
              刷新状态
            </ElButton>
            <ElButton
              v-if="info.task.desiredState === 'RUNNING'"
              size="small"
              :icon="VideoPause"
              :disabled="loading"
              @click="emit('toggleRun', info.task, 'stop')"
            >
              停止
            </ElButton>
            <ElButton
              v-else-if="info.task.publishedVersion !== '0'"
              size="small"
              type="primary"
              plain
              :icon="VideoPlay"
              :disabled="loading"
              @click="emit('toggleRun', info.task, 'start')"
            >
              启动
            </ElButton>
            <ElButton size="small" :icon="Edit" @click="emit('edit', info.task)">编辑</ElButton>
            <ElButton
              v-if="previewLabel"
              size="small"
              :type="previewLabel === '检测预览' ? 'danger' : 'primary'"
              plain
              :icon="VideoCamera"
              @click="emit('preview', info.task)"
            >
              {{ previewLabel }}
            </ElButton>
            <ElButton size="small" :icon="Document" @click="emit('openResults', info.task)">
              结果
            </ElButton>
            <ElButton link type="danger" :disabled="loading" @click="emit('remove', info.task)">
              删除任务
            </ElButton>
          </div>
        </div>

        <div class="summary-metrics">
          <div class="metric-item">
            <span class="metric-item__label">期望状态</span>
            <ElTag :type="desiredStatusTag(info.task.desiredState)" effect="plain">
              {{ statusLabel(info.task.desiredState) }}
            </ElTag>
          </div>

          <div class="metric-item">
            <span class="metric-item__label">实际状态</span>
            <ElTag :type="actualStatusTag(info.task.actualState)" effect="light">
              {{ statusLabel(info.task.actualState) }}
            </ElTag>
          </div>
        </div>

        <ElAlert
          v-if="info.task.reason"
          type="warning"
          show-icon
          :closable="false"
          :title="`状态说明：${info.task.reason}`"
          class="reason-alert"
        />
      </section>

      <RequestError v-if="error" :error="error" />

      <!-- Detail Tabs -->
      <ElTabs v-model="activeTab" class="detail-tabs">
        <ElTabPane label="任务配置" name="config">
          <ElDescriptions :column="2" border class="overview-desc">
            <ElDescriptionsItem label="运行方式">
              {{ info.draft.runMode === 'SHADOW' ? '试运行' : '正式运行' }}
            </ElDescriptionsItem>
            <ElDescriptionsItem label="算力节点">
              {{
                info.draft.targetNodeId ? nodeMap[info.draft.targetNodeId] || '已指定' : '自动分配'
              }}
            </ElDescriptionsItem>
            <ElDescriptionsItem label="监控计划">
              {{ scheduleSummary(info.draft.schedule) }}
            </ElDescriptionsItem>
            <ElDescriptionsItem label="分析频率">
              {{ samplingSummary(info.draft.sampling) }}
            </ElDescriptionsItem>
            <ElDescriptionsItem label="分析分辨率">
              <span class="sf-mono">{{ formatResolution(info.draft.inferenceResolution) }}</span>
            </ElDescriptionsItem>
            <ElDescriptionsItem label="实时预览">
              {{
                info.draft.previewPolicy === 'ALWAYS'
                  ? '始终开启'
                  : info.draft.previewPolicy === 'OFF'
                    ? '关闭'
                    : '按需开启'
              }}
            </ElDescriptionsItem>
            <ElDescriptionsItem label="共用区域">
              {{
                info.draft.defaultRegions.length
                  ? `${info.draft.defaultRegions.length} 个区域`
                  : '全画面'
              }}
            </ElDescriptionsItem>
            <ElDescriptionsItem label="证据留存">
              {{
                [
                  info.draft.evidence.saveRawImage ? '原图' : null,
                  '标注图',
                  info.draft.evidence.preRecordSeconds
                    ? `前录 ${info.draft.evidence.preRecordSeconds}s`
                    : null,
                  info.draft.evidence.postRecordSeconds
                    ? `后录 ${info.draft.evidence.postRecordSeconds}s`
                    : null,
                ]
                  .filter(Boolean)
                  .join('、') || '未开启'
              }}
            </ElDescriptionsItem>
          </ElDescriptions>

          <h4 class="sub-heading">已绑定检测场景（{{ info.draft.scenarios.length }}）</h4>
          <ElTable :data="info.draft.scenarios" border empty-text="暂未绑定检测场景">
            <ElTableColumn label="场景名称" min-width="160">
              <template #default="{ row }">
                <div class="cell-primary">
                  {{ sceneMap[row.scenarioId]?.name || row.scenarioId }}
                </div>
                <div v-if="sceneMap[row.scenarioId]?.scenarioCode" class="table-secondary sf-mono">
                  {{ sceneMap[row.scenarioId].scenarioCode }}
                </div>
              </template>
            </ElTableColumn>
            <ElTableColumn
              v-for="field in numericParameters"
              :key="field.key"
              :label="field.label"
              min-width="115"
            >
              <template #default="{ row }">
                <div class="param-detail-cell">
                  <span class="sf-mono">{{ numericDetail(row as Binding, field.key).text }}</span>
                  <ElTag
                    v-if="numericDetail(row as Binding, field.key).overridden"
                    size="small"
                    type="primary"
                    effect="plain"
                  >
                    自定义
                  </ElTag>
                </div>
              </template>
            </ElTableColumn>
            <ElTableColumn label="区域命中" min-width="150">
              <template #default="{ row }">
                <div class="param-detail-cell">
                  <span>{{ regionHit(row as Binding).text }}</span>
                  <ElTag
                    v-if="regionHit(row as Binding).overridden"
                    size="small"
                    type="primary"
                    effect="plain"
                  >
                    自定义
                  </ElTag>
                </div>
              </template>
            </ElTableColumn>
            <ElTableColumn label="检测范围" min-width="130">
              <template #default="{ row }">
                {{ regionSummary(row.regionMode, row.regions.length) }}
              </template>
            </ElTableColumn>
            <ElTableColumn label="扩展与高级" min-width="180">
              <template #default="{ row }">
                <div v-if="extraAndAdvancedSummary(row as Binding).length" class="extra-adv-tags">
                  <ElTag
                    v-for="item in extraAndAdvancedSummary(row as Binding)"
                    :key="item"
                    size="small"
                    type="primary"
                    effect="plain"
                  >
                    {{ item }}
                  </ElTag>
                </div>
                <span v-else class="meta-muted">—</span>
              </template>
            </ElTableColumn>
          </ElTable>
        </ElTabPane>

        <ElTabPane label="高级信息" name="advanced" lazy>
          <ElDescriptions border :column="2">
            <ElDescriptionsItem label="任务 ID">
              {{ info.task.id }}
              <ElButton link type="primary" @click="copyText(info.task.id)">复制</ElButton>
            </ElDescriptionsItem>
            <ElDescriptionsItem label="通道 ID">{{ info.task.cameraId }}</ElDescriptionsItem>
            <ElDescriptionsItem v-if="info.draft.targetNodeId" label="指定节点">
              {{ nodeMap[info.draft.targetNodeId] || info.draft.targetNodeId }}
            </ElDescriptionsItem>
          </ElDescriptions>
          <div class="summary-metrics">
            <div class="metric-item">
              <span class="metric-item__label">发布 / 节点已生效</span>
              <div class="metric-version">
                <span class="sf-mono">
                  {{
                    info.task.publishedVersion === '0' ? '未发布' : 'v' + info.task.publishedVersion
                  }}
                  /
                  {{ info.task.appliedVersion ? 'v' + info.task.appliedVersion : '—' }}
                </span>
                <ElTag v-if="hasPendingSync" size="small" type="warning" effect="plain"
                  >待同步</ElTag
                >
              </div>
            </div>

            <div class="metric-item">
              <span class="metric-item__label">最近有效汇报</span>
              <span class="metric-time">
                {{ info.task.observedAt ? formatDateTime(info.task.observedAt) : '暂无汇报' }}
              </span>
            </div>
          </div>
          <ElSkeleton v-if="advancedLoading" animated :rows="3" />
          <template v-else-if="advancedError">
            <RequestError :error="advancedError" />
            <ElButton size="small" @click="loadAdvanced">重试加载</ElButton>
          </template>
          <h3 v-if="diagnostics">运行记录</h3>
          <ElTable
            v-if="diagnostics"
            :data="diagnostics.runs"
            border
            empty-text="暂无节点分配与运行记录"
          >
            <ElTableColumn label="算力节点" min-width="150">
              <template #default="{ row }">
                <div class="cell-primary">{{ nodeMap[row.nodeId] || row.nodeId }}</div>
                <div v-if="nodeMap[row.nodeId]" class="table-secondary sf-mono">
                  {{ row.nodeId }}
                </div>
              </template>
            </ElTableColumn>
            <ElTableColumn label="版本 / 序号" width="110">
              <template #default="{ row }">
                <span class="sf-mono">v{{ row.taskVersion }} · #{{ row.epoch }}</span>
              </template>
            </ElTableColumn>
            <ElTableColumn label="节点回执" width="130">
              <template #default="{ row }">
                <ElTag :type="actualStatusTag(row.state)" effect="plain" size="small">
                  {{ statusLabel(row.state) }}
                </ElTag>
              </template>
            </ElTableColumn>
            <ElTableColumn label="说明" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ row.reasonCode || '—' }}</template>
            </ElTableColumn>
            <ElTableColumn label="开始 / 停止时间" min-width="165">
              <template #default="{ row }">
                <div>{{ row.startedAt ? formatDateTime(row.startedAt) : '—' }}</div>
                <div v-if="row.stoppedAt" class="table-secondary">
                  止 {{ formatDateTime(row.stoppedAt) }}
                </div>
              </template>
            </ElTableColumn>
            <ElTableColumn prop="runId" label="运行 ID" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="sf-mono">{{ row.runId || '—' }}</span>
              </template>
            </ElTableColumn>
          </ElTable>
          <h3 v-if="diagnostics">发布快照</h3>
          <div v-if="versions.length" class="versions-pane">
            <div class="version-pills">
              <button
                v-for="v in versions"
                :key="v.taskVersion"
                type="button"
                class="version-pill"
                :class="{ 'is-active': activeVersionObj?.taskVersion === v.taskVersion }"
                @click="selectedVersion = v.taskVersion"
              >
                发布版本 v{{ v.taskVersion }}
              </button>
            </div>
            <JsonInspector
              v-if="activeVersionObj"
              :value="activeVersionObj.configuration"
              :initially-expanded="false"
            />
          </div>
          <ElEmpty v-else-if="diagnostics" :image-size="60" description="此任务尚未发布过版本" />
        </ElTabPane>
      </ElTabs>
    </div>
  </ElDrawer>
</template>

<style scoped>
.detail-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.summary-card {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px 18px;
  border-radius: var(--sf-radius-md);
  background: var(--sf-surface-subtle);
  border: 1px solid var(--sf-border);
}

.summary-card__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.summary-card__identity {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.summary-card__identity h3 {
  margin: 0;
  font-size: var(--sf-fs-section);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.summary-card__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-secondary);
}

.summary-card__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.summary-card__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.summary-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--sf-border);
}

.metric-item {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
}

.metric-item__label {
  font-size: var(--sf-fs-caption);
  color: var(--sf-text-secondary);
}

.metric-version {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.metric-time {
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-primary);
  font-variant-numeric: tabular-nums;
}

.reason-alert {
  margin-top: 2px;
}

.cell-primary {
  font-weight: 500;
  color: var(--sf-text-primary);
}

.param-detail-cell {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.overview-desc {
  margin-bottom: 18px;
}

.extra-adv-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.sub-heading {
  margin: 0 0 10px;
  font-size: var(--sf-fs-body);
  font-weight: 600;
  color: var(--sf-text-primary);
}

.versions-pane {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.version-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.version-pill {
  height: 30px;
  padding: 0 12px;
  border-radius: var(--sf-radius-pill);
  border: 1px solid var(--sf-border);
  background: var(--sf-surface);
  color: var(--sf-text-regular);
  font-size: var(--sf-fs-sub);
  cursor: pointer;
}

.version-pill.is-active {
  background: var(--sf-primary);
  border-color: var(--sf-primary);
  color: #ffffff;
  font-weight: 500;
}

@media (max-width: 720px) {
  .summary-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>

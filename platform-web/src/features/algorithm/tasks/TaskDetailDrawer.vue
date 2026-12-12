<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import {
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
  ElTooltip,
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
import { sourceDisplay, sourceTime } from './sourceHealth'
import * as api from './api/api'
import {
  applicationLabel,
  pendingSettings,
  publishedSettings,
  requestedAction,
  taskHint,
  taskStatus,
} from './taskFeedback'
import {
  actualStatusTag,
  formatResolution,
  recordingHint,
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
  uncertainAdvice?: string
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
const source = computed(() => props.info && sourceDisplay(props.info.task))
const health = computed(() => props.info?.task.sourceHealth)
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

const showAllSettings = ref(false)
const settings = computed(() => {
  const info = props.info
  return info && info.task.publishedVersion !== '0'
    ? publishedSettings(info.task, info.draft, info.scenes)
    : []
})
const visibleSettings = computed(() =>
  showAllSettings.value
    ? settings.value
    : settings.value.filter((setting) => setting.changed || !setting.comparable),
)

const hasPendingSync = computed(() => {
  const t = props.info?.task
  return t && pendingSettings(t)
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
  showAllSettings.value = false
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
    <div v-if="info" :key="info.task.id" class="detail-body">
      <!-- Top Summary Card -->
      <section class="summary-card">
        <div class="summary-card__top">
          <div class="summary-card__identity">
            <h3>
              {{ info.task.cameraName }}
              <ElTag
                :type="
                  source && source.tone !== 'success'
                    ? 'info'
                    : actualStatusTag(info.task.actualState)
                "
                >{{ taskStatus(info.task.actualState, info.task.publishedVersion) }}</ElTag
              >
            </h3>
            <div
              class="summary-card__meta"
              v-if="requestedAction(info.task) || applicationLabel(info.task)"
            >
              <span v-if="requestedAction(info.task)">{{ requestedAction(info.task) }}</span>
              <span v-if="applicationLabel(info.task)">{{ applicationLabel(info.task) }}</span>
            </div>
          </div>

          <div class="summary-card__actions">
            <ElButton size="small" :icon="Refresh" :loading="loading" @click="emit('refresh')">
              {{ uncertainAdvice ? '查看任务状态' : '刷新状态' }}
            </ElButton>
            <ElButton
              v-if="info.task.desiredState === 'RUNNING'"
              size="small"
              :icon="VideoPause"
              :disabled="loading"
              @click="emit('toggleRun', info.task, 'stop')"
            >
              {{ info.task.actualState === 'WAITING_NODE' ? '取消启动' : '停止' }}
            </ElButton>
            <ElTooltip
              v-else-if="info.task.publishedVersion !== '0'"
              content="使用上次发布的设置启动。要启用草稿，请先编辑并选择“保存并启动”。"
            >
              <ElButton
                size="small"
                type="primary"
                plain
                :icon="VideoPlay"
                :disabled="loading"
                @click="emit('toggleRun', info.task, 'start')"
              >
                启动已发布设置
              </ElButton></ElTooltip
            >
            <ElTooltip
              v-if="info.task.reason !== 'SCENARIO_DISABLED'"
              content="保存草稿后，选择“保存并启动”才会启用新设置。"
            >
              <ElButton size="small" :icon="Edit" @click="emit('edit', info.task)">编辑</ElButton>
            </ElTooltip>
            <ElButton
              v-if="previewLabel"
              size="small"
              type="primary"
              plain
              :icon="VideoCamera"
              @click="emit('preview', info.task)"
            >
              {{ previewLabel === '原始预览' ? '查看相机画面' : previewLabel }}
            </ElButton>
            <ElButton size="small" :icon="Document" @click="emit('openResults', info.task)">
              结果
            </ElButton>
            <ElButton link type="danger" :disabled="loading" @click="emit('remove', info.task)">
              删除任务
            </ElButton>
          </div>
        </div>

        <section v-if="source" class="source-health" aria-label="视频源健康">
          <div class="source-health__status" role="status">
            <strong>视频源健康</strong>
            <ElTag :type="source.tone" size="small">{{ source.label }}</ElTag>
            <span v-if="source.fault">检测中断 {{ source.duration }}</span>
            <span v-else-if="source.duration">上次中断 {{ source.duration }}</span>
          </div>
          <div v-if="source.fault" class="source-health__reason">
            {{ source.reason || '视频源不可用'
            }}<span v-if="health?.reasonCode">（{{ health.reasonCode }}）</span>。
            {{
              health?.sourceState === 'RECONNECTING'
                ? '正在自动重连，请检查相机和网络。'
                : '请检查相机连接和码流设置。'
            }}
          </div>
          <div
            v-else-if="health?.reasonCode === 'SOURCE_HEALTH_STALE'"
            class="source-health__reason"
          >
            30 秒未收到视频源状态，请检查节点连接（SOURCE_HEALTH_STALE）。
          </div>
          <div v-if="health" class="source-health__times">
            <span
              >最近画面 <b>{{ formatDateTime(sourceTime(health.lastFrameAt)) }}</b></span
            >
            <span
              >最近有效检测 <b>{{ formatDateTime(sourceTime(health.lastObservedAt)) }}</b></span
            >
            <span v-if="health.interruptedAt"
              >最近中断 <b>{{ formatDateTime(sourceTime(health.interruptedAt)) }}</b></span
            >
            <span v-if="health.recoveredAt"
              >画面恢复 <b>{{ formatDateTime(sourceTime(health.recoveredAt)) }}</b></span
            >
            <span
              >最近上报 <b>{{ formatDateTime(sourceTime(health.reportedAt)) }}</b></span
            >
          </div>
        </section>
        <div v-if="taskHint(info.task)" role="status" class="reason-alert">
          <span>{{ taskHint(info.task) }}</span>
          <ElButton
            v-if="info.task.reason === 'SCENARIO_DISABLED'"
            size="small"
            type="primary"
            :disabled="loading"
            @click="emit('edit', info.task)"
            >查看场景</ElButton
          >
        </div>
      </section>

      <RequestError v-if="error" :error="error" :advice="uncertainAdvice" action="处理任务" />

      <!-- Detail Tabs -->
      <ElTabs v-model="activeTab" class="detail-tabs">
        <ElTabPane label="任务设置" name="config">
          <template v-if="info.task.publishedVersion !== '0'">
            <div class="compare-heading">
              <span v-if="!visibleSettings.length">这 5 项设置没有差异</span>
              <span v-else>{{ showAllSettings ? '设置对比' : '需核对的设置' }}</span>
              <ElButton
                v-if="showAllSettings || visibleSettings.length < settings.length"
                link
                type="primary"
                :aria-expanded="showAllSettings"
                @click="showAllSettings = !showAllSettings"
                >{{ showAllSettings ? '收起对比' : '查看全部 5 项' }}</ElButton
              >
            </div>
            <table v-if="visibleSettings.length" class="settings-compare">
              <thead>
                <tr>
                  <th scope="col">设置项</th>
                  <th scope="col">已发布设置</th>
                  <th scope="col">草稿设置</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="setting in visibleSettings"
                  :key="setting.label"
                  :class="{ changed: setting.changed }"
                >
                  <th scope="row">{{ setting.label }}</th>
                  <td>{{ setting.published === '—' ? '无法比较' : setting.published }}</td>
                  <td>
                    {{ setting.saved === '—' ? '无法比较' : setting.saved }}
                    <ElTag size="small" type="warning" v-if="setting.changed">有差异</ElTag>
                  </td>
                </tr>
              </tbody>
            </table>
          </template>
          <details class="draft-details" :open="info.task.publishedVersion === '0'">
            <summary>草稿设置明细</summary>
            <ElDescriptions :column="2" border class="overview-desc">
              <ElDescriptionsItem label="运行方式">
                {{ info.draft.runMode === 'SHADOW' ? '试运行' : '正式运行' }}
              </ElDescriptionsItem>
              <ElDescriptionsItem label="处理设备">
                {{
                  info.draft.targetNodeId
                    ? nodeMap[info.draft.targetNodeId] || '已指定'
                    : '自动分配'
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
              <ElDescriptionsItem label="默认图片与录像">
                {{ info.draft.evidence.saveRawImage ? '标注图、原图' : '标注图' }}。
                {{ recordingHint(info.draft.evidence) }}
              </ElDescriptionsItem>
            </ElDescriptions>

            <h4 class="sub-heading">已绑定检测场景（{{ info.draft.scenarios.length }}）</h4>
            <ElTable :data="info.draft.scenarios" border empty-text="暂未绑定检测场景">
              <ElTableColumn label="场景名称" min-width="122">
                <template #default="{ row }">
                  <div class="cell-primary">
                    {{ sceneMap[row.scenarioId]?.name || '场景名称暂不可用' }}
                  </div>
                </template>
              </ElTableColumn>
              <ElTableColumn
                v-for="field in numericParameters"
                :key="field.key"
                :label="field.label"
                min-width="100"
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
              <ElTableColumn label="区域命中" min-width="126">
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
              <ElTableColumn label="检测范围" min-width="102">
                <template #default="{ row }">
                  {{ regionSummary(row.regionMode, row.regions.length) }}
                </template>
              </ElTableColumn>
              <ElTableColumn label="扩展与高级" min-width="158">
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
                    <span v-if="row.evidence">
                      {{ recordingHint(row.evidence) }}
                    </span>
                  </div>
                  <span v-else class="meta-muted">—</span>
                </template>
              </ElTableColumn>
            </ElTable>
          </details>
        </ElTabPane>

        <ElTabPane label="高级信息" name="advanced" lazy>
          <ElDescriptions border :column="2">
            <ElDescriptionsItem v-if="info.task.reason" label="状态原因代码">{{
              info.task.reason
            }}</ElDescriptionsItem>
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
            <ElTableColumn label="算力节点" min-width="136">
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
            <ElTableColumn label="节点回执" width="116">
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
.source-health {
  display: grid;
  gap: 8px;
  border-top: 1px solid var(--sf-border);
  padding-top: 12px;
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-secondary);
}
.source-health__status {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  color: var(--sf-text-primary);
}
.source-health__reason {
  color: var(--sf-text-regular);
  overflow-wrap: anywhere;
}
.source-health__times {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(240px, 100%), 1fr));
  gap: 6px 12px;
  font-variant-numeric: tabular-nums;
}
.source-health__times b {
  font-weight: 500;
  color: var(--sf-text-regular);
}

.settings-compare {
  width: 100%;
  table-layout: fixed;
  border-collapse: collapse;
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-body);
}
.settings-compare :is(th, td) {
  padding: 8px;
  border: 1px solid var(--sf-border);
  text-align: left;
  overflow-wrap: anywhere;
}
.settings-compare th {
  font-weight: 500;
  background: var(--sf-surface-subtle);
}
.settings-compare th:first-child {
  width: 23%;
}
.settings-compare .changed td:last-child {
  background: var(--sf-warning-soft);
  font-weight: 600;
}
.compare-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 10px;
  color: var(--sf-text-regular);
}
.draft-details {
  margin-top: 14px;
}
.draft-details summary {
  cursor: pointer;
  font-weight: 500;
  padding: 10px 0;
  color: var(--sf-text-primary);
}
.summary-card__identity h3 {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
  overflow-wrap: anywhere;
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
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  border-radius: var(--sf-radius-sm);
  padding: 8px 12px;
  background: var(--sf-warning-soft);
  color: var(--sf-text-primary);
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

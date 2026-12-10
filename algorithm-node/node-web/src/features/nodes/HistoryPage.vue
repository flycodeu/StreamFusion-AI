<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElDrawer,
  ElEmpty,
  ElTable,
  ElTableColumn,
  ElTag,
  ElTooltip,
  vLoading,
} from 'element-plus'
import { CopyDocument, Refresh } from '@element-plus/icons-vue'
import { errorText, requestJson, requestText } from '../../api/client'
import { copyValue } from '../resources/format'

interface ResolutionSize {
  width: number
  height: number
}

interface HistoryRow {
  source: string
  originAddress: string
  assignmentId: string
  version: number
  taskId: string
  epoch: number
  digest: string
  digestShort: string
  state: string
  receivedAt: string
  stoppedAt: string | null
  taskName: string | null
  runMode: string | null
  deviceName: string | null
  cameraName: string | null
  streamUsage: string | null
  sourceResolution: ResolutionSize | null
  referenceResolution: ResolutionSize | null
  inferenceResolution: ResolutionSize | null
  scenarioNames: string[]
}

interface HistoryPayload {
  items: HistoryRow[]
  page: number
  hasPrevious: boolean
  hasNext: boolean
}

const STREAM_USAGE_LABELS: Record<string, string> = {
  MAIN: '主码流',
  SUB: '子码流',
  THIRD: '三码流',
}

const data = ref<HistoryPayload | null>(null)
const page = ref(1)
const loading = ref(false)
const error = ref('')
const specRow = ref<HistoryRow | null>(null)
const specLoading = ref(false)
const specContent = ref('')
const specError = ref('')

let loadSeq = 0
let specSeq = 0

function formatResolution(res: ResolutionSize | null | undefined): string {
  if (!res || !res.width || !res.height) return ''
  return `${res.width}×${res.height}`
}

function primaryDeviceLabel(row: HistoryRow): string {
  return row.deviceName || row.cameraName || row.taskName || row.taskId
}

function secondaryDeviceMeta(row: HistoryRow): string {
  const parts: string[] = []
  if (row.cameraName && row.deviceName && row.cameraName !== row.deviceName) {
    parts.push(`通道：${row.cameraName}`)
  }
  const primary = primaryDeviceLabel(row)
  if (row.taskName && row.taskName !== primary) {
    parts.push(row.taskName)
  }
  return parts.join(' · ')
}

function streamUsageLabel(usage: string | null | undefined): string {
  if (!usage) return ''
  return STREAM_USAGE_LABELS[usage.toUpperCase()] ?? usage
}

function primaryResolutionText(row: HistoryRow): string {
  return formatResolution(row.sourceResolution) || formatResolution(row.referenceResolution) || '—'
}

function resolutionSubtext(row: HistoryRow): string {
  const hints: string[] = []
  if (!row.sourceResolution && row.referenceResolution) {
    hints.push('参考帧')
  } else {
    const usage = streamUsageLabel(row.streamUsage)
    if (usage) hints.push(usage)
  }
  const infer = formatResolution(row.inferenceResolution)
  const src = formatResolution(row.sourceResolution || row.referenceResolution)
  if (infer && infer !== src) {
    hints.push(`推理 ${infer}`)
  }
  return hints.join(' · ')
}

async function load(targetPage = page.value): Promise<void> {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await requestJson<HistoryPayload>('/node/api/nodes/history/', {
      params: { page: targetPage },
    })
    if (seq !== loadSeq) return
    data.value = res
    page.value = targetPage
  } catch (err) {
    if (seq !== loadSeq) return
    error.value = errorText(err, '读取任务记录失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function openSpec(row: HistoryRow): Promise<void> {
  const seq = ++specSeq
  specRow.value = row
  specLoading.value = true
  specContent.value = ''
  specError.value = ''
  try {
    const url = `/node/api/nodes/history/${encodeURIComponent(row.source)}/${encodeURIComponent(row.assignmentId)}/${row.version}/spec/`
    const text = await requestText(url)
    if (seq !== specSeq) return
    specContent.value = text
  } catch (err) {
    if (seq !== specSeq) return
    specError.value = errorText(err, '读取任务快照失败')
  } finally {
    if (seq === specSeq) specLoading.value = false
  }
}

onMounted(() => void load(1))
</script>

<template>
  <div class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <span class="sf-section-title">平台下发任务记录</span>
        <span v-if="data" class="sf-count-pill">第 {{ page }} 页 · {{ data.items.length }} 条</span>
      </div>
      <div class="sf-toolbar-group">
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load()">刷新</ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />

    <section class="sf-card">
      <ElTable v-loading="loading" :data="data?.items ?? []" border style="width: 100%">
        <template #empty>
          <ElEmpty :image-size="64" description="暂无平台任务下发记录" />
        </template>

        <ElTableColumn label="设备 / 任务" min-width="220">
          <template #default="{ row }">
            <div class="history-primary-cell">
              <div class="history-primary-cell__top">
                <span class="history-device-name" :title="primaryDeviceLabel(row as HistoryRow)">
                  {{ primaryDeviceLabel(row as HistoryRow) }}
                </span>
                <ElTag
                  v-if="(row as HistoryRow).runMode === 'SHADOW'"
                  size="small"
                  type="info"
                  effect="plain"
                >
                  试运行
                </ElTag>
              </div>
              <span
                v-if="secondaryDeviceMeta(row as HistoryRow)"
                class="history-sub"
                :title="secondaryDeviceMeta(row as HistoryRow)"
              >
                {{ secondaryDeviceMeta(row as HistoryRow) }}
              </span>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="检测场景" min-width="150">
          <template #default="{ row }">
            <div v-if="(row as HistoryRow).scenarioNames?.length" class="history-scenarios">
              <ElTag
                v-for="(scene, idx) in (row as HistoryRow).scenarioNames.slice(0, 2)"
                :key="idx"
                size="small"
                type="primary"
                effect="light"
              >
                {{ scene }}
              </ElTag>
              <ElTooltip
                v-if="(row as HistoryRow).scenarioNames.length > 2"
                :content="(row as HistoryRow).scenarioNames.slice(2).join('、')"
                placement="top"
              >
                <ElTag size="small" type="info" effect="plain">
                  +{{ (row as HistoryRow).scenarioNames.length - 2 }}
                </ElTag>
              </ElTooltip>
            </div>
            <span v-else class="history-muted">—</span>
          </template>
        </ElTableColumn>

        <ElTableColumn label="源分辨率" width="144" align="center">
          <template #default="{ row }">
            <div class="history-res-cell">
              <span class="sf-mono">{{ primaryResolutionText(row as HistoryRow) }}</span>
              <span v-if="resolutionSubtext(row as HistoryRow)" class="history-sub">
                {{ resolutionSubtext(row as HistoryRow) }}
              </span>
            </div>
          </template>
        </ElTableColumn>

        <ElTableColumn label="状态" width="94" align="center">
          <template #default="{ row }">
            <ElTag
              size="small"
              effect="plain"
              :type="(row as HistoryRow).stoppedAt ? 'info' : 'success'"
            >
              {{ (row as HistoryRow).stoppedAt ? '已撤销' : '已接收' }}
            </ElTag>
          </template>
        </ElTableColumn>

        <ElTableColumn prop="receivedAt" label="接收时间" width="166" />

        <ElTableColumn label="停止时间" width="166">
          <template #default="{ row }">
            {{ (row as HistoryRow).stoppedAt || '—' }}
          </template>
        </ElTableColumn>

        <ElTableColumn label="来源平台" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ (row as HistoryRow).originAddress }}</span>
          </template>
        </ElTableColumn>

        <ElTableColumn label="操作" width="98" fixed="right" align="center">
          <template #default="{ row }">
            <ElButton link type="primary" @click="openSpec(row as HistoryRow)">查看 Spec</ElButton>
          </template>
        </ElTableColumn>
      </ElTable>

      <div v-if="data && (data.hasPrevious || data.hasNext)" class="sf-pager-row">
        <ElButton size="small" :disabled="!data.hasPrevious || loading" @click="load(page - 1)">
          上一页
        </ElButton>
        <span class="sf-section-sub">第 {{ page }} 页</span>
        <ElButton size="small" :disabled="!data.hasNext || loading" @click="load(page + 1)">
          下一页
        </ElButton>
      </div>
    </section>

    <ElDrawer
      :model-value="Boolean(specRow)"
      :title="`历史任务快照 · ${specRow ? primaryDeviceLabel(specRow) : ''}`"
      size="min(720px, 94vw)"
      destroy-on-close
      @close="specRow = null"
    >
      <div v-loading="specLoading" class="spec-drawer">
        <ElDescriptions v-if="specRow" :column="2" border size="small" class="spec-meta">
          <ElDescriptionsItem label="设备名称">
            {{ specRow.deviceName || '—' }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="监控通道">
            {{ specRow.cameraName || '—' }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="任务名称">
            {{ specRow.taskName || '—' }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="检测场景">
            {{ specRow.scenarioNames?.length ? specRow.scenarioNames.join('、') : '—' }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="源分辨率">
            <span class="sf-mono">{{ primaryResolutionText(specRow) }}</span>
            <span v-if="!specRow.sourceResolution && specRow.referenceResolution" class="spec-hint">
              （参考帧）
            </span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="推理分辨率">
            <span class="sf-mono">
              {{ formatResolution(specRow.inferenceResolution) || '原始尺寸' }}
            </span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="任务 ID">
            <span class="sf-mono">{{ specRow.taskId }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="分配 ID">
            <span class="sf-mono">{{ specRow.assignmentId }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="版本 / 纪元">
            <span class="sf-mono">v{{ specRow.version }} / e{{ specRow.epoch }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="来源平台">
            <span class="sf-mono">{{ specRow.originAddress }}</span>
          </ElDescriptionsItem>
        </ElDescriptions>

        <ElAlert v-if="specError" :title="specError" type="error" show-icon :closable="false" />
        <template v-else-if="specContent">
          <div class="spec-actions">
            <span class="sf-mono">摘要 {{ specRow?.digestShort }}</span>
            <ElButton
              size="small"
              :icon="CopyDocument"
              @click="copyValue(specContent, '已复制快照内容')"
            >
              复制 Spec
            </ElButton>
          </div>
          <pre class="sf-code-pre">{{ specContent }}</pre>
        </template>
      </div>
    </ElDrawer>
  </div>
</template>

<style scoped>
.history-primary-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.history-primary-cell__top {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.history-device-name {
  font-weight: 500;
  color: var(--sf-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.history-sub {
  font-size: 12px;
  color: var(--sf-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.history-scenarios {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
}

.history-res-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}

.history-muted {
  color: var(--sf-text-secondary);
}

.spec-drawer {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 120px;
}

.spec-hint {
  font-size: 12px;
  color: var(--sf-text-secondary);
}

.spec-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
</style>

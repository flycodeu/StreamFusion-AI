<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElDrawer,
  ElEmpty,
  ElTable,
  ElTableColumn,
  ElTabPane,
  ElTabs,
  ElTag,
  vLoading,
} from 'element-plus'
import { taskStatus } from '../algorithm/tasks/taskFeedback'
import RequestError from '../../components/feedback/RequestError.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import { sessionState } from '../../session/state'
import { formatDateTime } from '../../utils/dateTime'
import { tasks } from '../algorithm/tasks/api/api'
import { actualStatusTag, desiredStatusTag, type Task } from '../algorithm/tasks/model'
import type { NodeRow } from './api'
import {
  admissionLabel,
  admissionTone,
  assignedTaskTotal,
  connectionLabel,
  connectionTone,
  effectiveMaxTasks,
  formatAddress,
  lastProbeLabel,
  formatGiBFromMiB,
  meterColor,
  runtimeLabel,
  runtimeTone,
  schedulableLabel,
  reportLabel,
  schedulableTone,
  taskLoadPercent,
} from './presentation'

const props = defineProps<{
  node: NodeRow
  probing?: boolean
  rotating?: boolean
}>()

const emit = defineEmits<{
  close: []
  probe: [nodeId: string]
  rotateToken: [nodeId: string]
}>()

const activeTab = ref('overview')
const page = ref(1)
const size = ref(10)
const loadedAt = ref('')
const total = ref(0)
const items = ref<Task[]>([])
const { run, error, loading } = useAsyncLoader()

const canSeeTasks = computed(() => !!sessionState.me?.modules.includes('algorithm_task'))
const maxCap = computed(() => effectiveMaxTasks(props.node))
const assignedTotal = computed(() => assignedTaskTotal(props.node))
const res = computed(() => props.node.resources)

const missingModelScenarios = computed(() => {
  if (!props.node.models) return []
  const covered = new Set<string>()
  for (const m of props.node.models) {
    for (const sc of m.scenarios) covered.add(sc)
  }
  return props.node.scenarios.map((s) => s.code).filter((code) => !covered.has(code))
})

function load(nextPage = page.value, nextSize = size.value) {
  return run(
    () => tasks({ nodeId: props.node.nodeId, desired: 'RUNNING', page: nextPage, size: nextSize }),
    (result) => {
      loadedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
      items.value = result.items
      total.value = result.total
      page.value = nextPage
      size.value = nextSize
    },
  )
}

watch(
  () => props.node.nodeId,
  () => {
    items.value = []
    total.value = 0
    loadedAt.value = ''
    page.value = 1
    if (canSeeTasks.value) void load(1, size.value)
  },
)

onMounted(() => {
  if (canSeeTasks.value) void load(1, size.value)
})
</script>

<template>
  <ElDrawer
    :model-value="true"
    :title="node.name"
    size="min(960px, 94vw)"
    class="management-drawer"
    destroy-on-close
    @close="emit('close')"
  >
    <section class="summary-card">
      <div class="summary-head">
        <div class="summary-identity">
          <span class="sf-mono id-pill">{{ node.nodeId }}</span>
          <ElTag :type="connectionTone(node.connectionState)" effect="plain" size="small">
            {{ connectionLabel(node.connectionState) }}
          </ElTag>
          <ElTag :type="runtimeTone(node.runtime)" effect="plain" size="small">
            {{ runtimeLabel(node.runtime) }}
          </ElTag>
          <ElTag :type="schedulableTone(node.schedulable)" effect="plain" size="small">
            调度：{{ schedulableLabel(node.schedulable) }}
          </ElTag>
          <ElTag
            v-if="
              node.connectionState === 'ONLINE' && !node.capabilityStale && node.admissionStatus
            "
            :type="admissionTone(node.admissionStatus)"
            effect="plain"
            size="small"
          >
            负荷：{{ admissionLabel(node.admissionStatus) }}
          </ElTag>
        </div>
        <div class="node-detail-toolbar">
          <ElButton
            size="small"
            :loading="probing"
            :disabled="!node.host || rotating"
            @click="emit('probe', node.nodeId)"
          >
            连通检测
          </ElButton>
          <ElButton
            size="small"
            :loading="rotating"
            :disabled="!node.version || probing"
            @click="emit('rotateToken', node.nodeId)"
          >
            重置凭据
          </ElButton>
        </div>
      </div>

      <div class="summary-metrics">
        <div class="metric-box">
          <span class="metric-label"
            >任务负载（运行 / 分配{{ maxCap != null ? ' / 上限' : '' }}）</span
          >
          <strong class="metric-value sf-mono">
            {{ node.runningTasks ?? '—' }} / {{ assignedTotal
            }}<template v-if="maxCap != null"> / {{ maxCap }}</template>
          </strong>
          <div class="meter-track">
            <div
              class="meter-fill"
              :style="{
                width: `${maxCap ? taskLoadPercent(node) : 0}%`,
                background: meterColor(maxCap ? taskLoadPercent(node) : null),
              }"
            />
          </div>
          <span class="metric-sub">
            <template v-if="node.assignmentCounts">
              运行 {{ node.assignmentCounts.running }} · 已收 {{ node.assignmentCounts.accepted }}
              <template v-if="node.assignmentCounts.pendingSync > 0">
                · 待发 {{ node.assignmentCounts.pendingSync }}
              </template>
              <template v-if="node.assignmentCounts.revoking > 0">
                · 撤回中 {{ node.assignmentCounts.revoking }}
              </template>
              <template v-if="node.assignmentCounts.failed > 0">
                · 异常 {{ node.assignmentCounts.failed }}
              </template>
            </template>
            <template v-else>
              {{ maxCap != null ? `软上限 ${maxCap}` : '动态不限' }}
            </template>
          </span>
        </div>

        <div class="metric-box">
          <span class="metric-label">CPU</span>
          <strong class="metric-value sf-mono">
            {{ res?.cpuPercent != null ? `${res.cpuPercent.toFixed(1)}%` : '—' }}
          </strong>
          <div class="meter-track">
            <div
              class="meter-fill"
              :style="{
                width: `${res?.cpuPercent ?? 0}%`,
                background: meterColor(res?.cpuPercent),
              }"
            />
          </div>
          <span class="metric-sub">
            {{ res?.cpuCores != null ? `${res.cpuCores} 核` : '核数待上报' }}
          </span>
        </div>

        <div class="metric-box">
          <span class="metric-label">内存</span>
          <strong class="metric-value sf-mono">
            {{ res?.memoryPercent != null ? `${res.memoryPercent.toFixed(1)}%` : '—' }}
          </strong>
          <div class="meter-track">
            <div
              class="meter-fill"
              :style="{
                width: `${res?.memoryPercent ?? 0}%`,
                background: meterColor(res?.memoryPercent),
              }"
            />
          </div>
          <span class="metric-sub sf-mono">
            {{ formatGiBFromMiB(res?.memoryUsedMiB) }} / {{ formatGiBFromMiB(res?.memoryTotalMiB) }}
          </span>
        </div>

        <div class="metric-box">
          <span class="metric-label">GPU / 显存</span>
          <strong class="metric-value sf-mono">
            <template v-if="res?.gpuCount && res.gpuCount > 0">
              {{ res.gpuPercent != null ? `${res.gpuPercent.toFixed(1)}%` : `×${res.gpuCount}` }}
            </template>
            <template v-else>—</template>
          </strong>
          <div class="meter-track">
            <div
              class="meter-fill"
              :style="{
                width: `${Math.max(res?.gpuPercent ?? 0, res?.vramPercent ?? 0)}%`,
                background: meterColor(Math.max(res?.gpuPercent ?? 0, res?.vramPercent ?? 0)),
              }"
            />
          </div>
          <span class="metric-sub sf-mono">
            <template v-if="res?.gpuCount && res.gpuCount > 0">
              {{ formatGiBFromMiB(res.vramUsedMiB) }} / {{ formatGiBFromMiB(res.vramTotalMiB) }}
              <template v-if="res.gpuTempC != null"> · {{ Math.round(res.gpuTempC) }}°C</template>
            </template>
            <template v-else>
              {{ res ? '无独立 GPU' : '资源待上报' }}
            </template>
          </span>
        </div>
      </div>

      <div class="summary-meta">
        <span>最近心跳：{{ formatDateTime(node.lastHeartbeatAt) }}</span>
        <span>平台最近接收：{{ formatDateTime(node.reportedAt) }}</span>
        <ElTag
          :type="node.reportStatus === 'CURRENT' ? 'success' : 'info'"
          effect="plain"
          size="small"
        >
          {{ reportLabel(node.reportStatus) }}
        </ElTag>
        <span v-if="res?.gpuName" class="sf-mono">{{ res.gpuName }}</span>
      </div>
    </section>

    <ElTabs v-model="activeTab" class="node-detail-tabs">
      <ElTabPane label="节点概览" name="overview">
        <ElDescriptions :column="2" border label-width="116px" class="node-detail-desc">
          <ElDescriptionsItem label="自报名称">
            {{ node.reportedName || '—' }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="实例标识">
            <span class="sf-mono">{{ node.instanceId || '—' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="管理地址">
            <span class="sf-mono">{{ formatAddress(node) }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="Runtime 模式">
            <span class="sf-mono">{{ node.runtimeMode || '—' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="接入凭据">
            <template v-if="node.tokenConfigured">
              <ElTag type="success" effect="plain" size="small">已配置</ElTag>
              <span v-if="node.tokenHint" class="sf-mono token-hint">{{ node.tokenHint }}</span>
            </template>
            <ElTag v-else type="info" effect="plain" size="small">未签发</ElTag>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="凭据更新时间">
            {{ formatDateTime(node.tokenUpdatedAt) }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="并发参考上限">
            {{ maxCap != null ? `${maxCap} 路` : '动态不限（按资源准入）' }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="鉴权码流授权">
            <ElTag
              :type="node.allowCredentialedStream ? 'success' : 'info'"
              effect="plain"
              size="small"
            >
              {{ node.allowCredentialedStream ? '允许含账密 RTSP' : '仅允许无鉴权流' }}
            </ElTag>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="连通检测">
            <ElTag
              v-if="node.lastProbeOk !== null"
              :type="node.lastProbeOk ? 'success' : 'danger'"
              effect="plain"
              size="small"
            >
              {{ node.lastProbeOk ? '通过' : '未通过' }}
            </ElTag>
            <span v-else class="table-secondary">未检测</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="最近检测时间">
            {{ formatDateTime(node.lastProbeAt) }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="检测摘要" :span="2">
            {{ lastProbeLabel(node) }}
            <details v-if="node.lastProbeMessage">
              <summary>排查信息</summary>
              {{ node.lastProbeMessage }}
            </details>
          </ElDescriptionsItem>
          <ElDescriptionsItem v-if="res?.diskTotalMiB" label="工作目录磁盘" :span="2">
            <span class="sf-mono">
              可用 {{ formatGiBFromMiB(res.diskFreeMiB) }} / 总量
              {{ formatGiBFromMiB(res.diskTotalMiB) }}
              <template v-if="res.diskPercent != null"
                >（已用 {{ res.diskPercent.toFixed(1) }}%）</template
              >
            </span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="备注" :span="2">
            {{ node.remark || '—' }}
          </ElDescriptionsItem>
        </ElDescriptions>
      </ElTabPane>

      <ElTabPane
        :label="`模型与场景 (${node.models?.length ?? '—'} / ${node.scenarios.length})`"
        name="capabilities"
      >
        <ElAlert
          v-if="missingModelScenarios.length"
          type="warning"
          show-icon
          :closable="false"
          class="mismatch-alert"
          :title="`声明场景尚未匹配到上报模型：${missingModelScenarios.join('、')}`"
        />

        <section class="node-detail-section">
          <h4 class="node-detail-section__title">已上报模型</h4>
          <ElTable
            v-if="node.models?.length"
            :data="node.models"
            border
            size="small"
            style="width: 100%"
          >
            <ElTableColumn prop="name" label="模型名称" min-width="160" show-overflow-tooltip />
            <ElTableColumn label="模型编码" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="sf-mono">{{ row.code }}</span>
              </template>
            </ElTableColumn>
            <ElTableColumn label="支持场景" min-width="220">
              <template #default="{ row }">
                <div class="scenario-tags">
                  <ElTag v-for="sc in row.scenarios" :key="sc" size="small" effect="plain">
                    {{ sc }}
                  </ElTag>
                </div>
              </template>
            </ElTableColumn>
          </ElTable>
          <ElEmpty
            v-else
            :image-size="48"
            :description="node.models === null ? '模型清单暂未上报' : '暂无上报模型'"
          />
        </section>

        <section class="node-detail-section">
          <h4 class="node-detail-section__title">节点声明场景</h4>
          <div v-if="node.scenarios.length" class="scenario-tags">
            <ElTag v-for="s in node.scenarios" :key="s.code" size="small" effect="plain">
              <span class="sf-mono">{{ s.code }}</span> · {{ s.revision }}
            </ElTag>
          </div>
          <span v-else class="table-secondary">节点暂未声明支持场景</span>
        </section>
      </ElTabPane>

      <ElTabPane
        v-if="canSeeTasks"
        :label="loadedAt ? '当前分配任务 (' + total + ')' : '当前分配任务'"
        name="tasks"
      >
        <section class="node-detail-section">
          <ElButton v-if="!error" size="small" :loading="loading" @click="load()">刷新</ElButton>
          <RequestError
            v-else
            :error="error"
            action="读取分配任务"
            :advice="
              loadedAt
                ? '更新失败，当前显示 ' + loadedAt + ' 的查询结果。'
                : '暂时无法读取分配任务。'
            "
            @retry="load()"
          />
          <ElTable
            v-if="!error || items.length"
            v-loading="loading"
            :data="items"
            border
            size="small"
            style="width: 100%"
          >
            <template #empty>
              <ElEmpty v-if="!loading" :image-size="48" description="当前节点暂无分配任务" />
            </template>
            <ElTableColumn prop="name" label="任务名称" min-width="150" show-overflow-tooltip />
            <ElTableColumn label="发布版本" width="88" align="center">
              <template #default="{ row }">
                <span class="sf-mono">v{{ row.publishedVersion }}</span>
              </template>
            </ElTableColumn>
            <ElTableColumn label="操作要求" width="96">
              <template #default="{ row }">
                <ElTag :type="desiredStatusTag(row.desiredState)" size="small" effect="plain">
                  {{
                    row.desiredState === 'RUNNING'
                      ? '启动'
                      : row.desiredState === 'STOPPED'
                        ? '停止'
                        : '待确认'
                  }}
                </ElTag>
              </template>
            </ElTableColumn>
            <ElTableColumn label="实际状态" min-width="146">
              <template #default="{ row }">
                <ElTag :type="actualStatusTag(row.actualState)" size="small" effect="plain">
                  {{ taskStatus(row.actualState, row.publishedVersion) }}
                </ElTag>
              </template>
            </ElTableColumn>
          </ElTable>
          <div v-if="total > 0" class="node-detail-pagination">
            <StandardPagination
              :page="page"
              :size="size"
              :total="total"
              :page-sizes="[10, 20]"
              small
              layout="total, prev, pager, next"
              @change="load"
            />
          </div>
        </section>
      </ElTabPane>
    </ElTabs>
  </ElDrawer>
</template>

<style scoped>
.summary-card {
  border: 1px solid var(--sf-border-light, #e5e7eb);
  border-radius: 10px;
  padding: 14px;
  background: var(--sf-surface-subtle, #f8fafc);
  margin-bottom: 16px;
}

.summary-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.summary-identity {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.id-pill {
  font-size: 12px;
  font-weight: 600;
  color: var(--sf-text-primary);
  padding: 2px 8px;
  border-radius: 6px;
  background: var(--sf-surface, #ffffff);
  border: 1px solid var(--sf-border-light, #e5e7eb);
}

.node-detail-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
}

.node-detail-toolbar :deep(.el-button + .el-button) {
  margin-left: 0;
}

.summary-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

@media (max-width: 640px) {
  .summary-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.metric-box {
  background: var(--sf-surface, #ffffff);
  border: 1px solid var(--sf-border-light, #e5e7eb);
  border-radius: 8px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.metric-label {
  font-size: 12px;
  color: var(--sf-text-secondary);
}

.metric-value {
  font-size: 16px;
  font-weight: 700;
  color: var(--sf-text-primary);
}

.meter-track {
  height: 4px;
  border-radius: 999px;
  background: var(--sf-border-light, #e5e7eb);
  overflow: hidden;
}

.meter-fill {
  height: 100%;
  border-radius: 999px;
  transition: width 0.25s ease;
}

.metric-sub {
  font-size: 11px;
  color: var(--sf-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.summary-meta {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 10px;
  font-size: 12px;
  color: var(--sf-text-secondary);
}

.node-detail-desc {
  margin-bottom: 12px;
}

.token-hint {
  margin-left: 8px;
  color: var(--sf-text-secondary);
}

.mismatch-alert {
  margin-bottom: 14px;
}

.node-detail-section {
  margin-top: 12px;
}

.node-detail-section__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.node-detail-section__head .node-detail-section__title {
  margin-bottom: 0;
}

.node-detail-section__title {
  margin: 0 0 10px;
  font-size: 14px;
  font-weight: 600;
  color: var(--sf-text-primary);
}

.scenario-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.node-detail-pagination {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
</style>

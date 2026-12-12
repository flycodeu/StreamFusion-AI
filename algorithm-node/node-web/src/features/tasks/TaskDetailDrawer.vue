<script setup lang="ts">
import { ElAlert, ElButton, ElDescriptions, ElDescriptionsItem, ElDrawer, ElTag } from 'element-plus'
import { CopyDocument, VideoPlay } from '@element-plus/icons-vue'
import { useRouter } from 'vue-router'
import ErrorDetails from '../../components/ErrorDetails.vue'
import { copyValue, fmtDateTime } from '../resources/format'
import { fmtMetric, observationSummary, observationTotals, type QueueNotice, type Subscription } from '../inference/monitor'
import { taskScenarioNames } from './localTypes'
import { desiredStateLabel, failureAdvice, runStateLabel, runStateTone, type UnifiedRow } from './taskStates'

defineProps<{
  row: UnifiedRow | null
  readAt: string | null
  stale: boolean
  metricsStale: boolean
  notice?: QueueNotice | null
  canPreview: boolean
  canRemove: boolean
  busy: boolean
  subscriptions: Subscription[]
}>()

const router = useRouter()

const emit = defineEmits<{
  close: []
  openPreview: [row: UnifiedRow]
  remove: [row: UnifiedRow]
}>()
</script>

<template>
  <ElDrawer
    :model-value="Boolean(row)"
    :title="row?.name"
    size="min(660px, 94vw)"
    destroy-on-close
    @close="emit('close')"
  >
    <div v-if="row" class="spec-drawer">
      <ElAlert v-if="stale" type="warning" :closable="false" :title="`更新失败，以下为 ${fmtDateTime(readAt)} 的任务状态。`" />
      <ElAlert v-if="metricsStale" type="warning" :closable="false" title="模型指标更新失败，请核对最近采集时间。" />
      <ElAlert v-if="notice" type="warning" :closable="false" :title="notice.summary" :description="notice.advice" />
      <ElAlert
        v-if="row.actualState === 'FAILED' || row.actualState === 'REJECTED' || (row.reasonCode && row.reasonCode !== 'STOP_REQUESTED')"
        type="error"
        show-icon
        :closable="false"
        :title="failureAdvice(row.reasonCode, row.sourceDisplay)"
      >
        <ErrorDetails snapshot :subject="`任务 ${row.taskId}`" :code="row.reasonCode" :time="readAt" :trace-id="row.traceId" />
      </ElAlert>
      <ElDescriptions :column="2" border size="small">
        <ElDescriptionsItem label="来源">
          {{ row.origin === 'LOCAL' ? '节点本地任务' : '平台下发任务' }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="场景">{{ taskScenarioNames(row.scenario) }}</ElDescriptionsItem>
        <ElDescriptionsItem v-if="row.sourceDisplay" label="视频源" :span="2">
          <span class="sf-mono">{{ row.sourceDisplay }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="实际状态">
          <ElTag size="small" :type="runStateTone(row.actualState)" effect="plain">
            {{ runStateLabel(row.actualState, row.phase) }}
          </ElTag>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="期望状态">{{ desiredStateLabel(row.desiredState) }}</ElDescriptionsItem>
      </ElDescriptions>

      <div v-if="canPreview">
        <ElButton size="small" type="primary" :icon="VideoPlay" @click="emit('openPreview', row)">
          预览
        </ElButton>
      </div>

      <details v-for="{ model, member } in subscriptions" :key="model.modelCode" class="metrics spec-advanced">
        <summary>模型运行指标 · {{ model.modelCode }}</summary>
        <div class="sf-section-head">
          <strong>{{ model.modelCode }} · {{ model.occupied }}/{{ model.limit }} 路</strong>
          <ElButton link type="primary" @click="router.push({ name: 'resources', query: { model: model.modelCode } })">查看实例</ElButton>
        </div>
        <div class="sf-section-sub">实例排队 P95 {{ fmtMetric(model.queueP95Ms) }} ms · 采集于 {{ fmtDateTime(member.sampledAt) }}</div>
        <div v-for="b in member.bindings" :key="b.bindingId" class="binding">
          <b>{{ b.bindingId }}</b>
          <span>{{ observationSummary(b) }} · 跟踪 {{ b.trackFps }} FPS</span>
          <span>{{ observationTotals(b) }}</span>
          <span>本路排队 / 推理 P95 {{ fmtMetric(b.queueP95Ms) }} / {{ fmtMetric(b.inferenceP95Ms) }} ms</span>
          <small>累计无帧 {{ b.noFrame }} · 替换 {{ b.replaced }} · 过期 {{ b.expired }} · 失败 {{ b.failures }}</small>
          <small>最近有效观察 {{ fmtDateTime(b.lastObservedAt) }}</small>
        </div>
      </details>
      <details class="spec-advanced">
        <summary>高级信息</summary>
        <div class="spec-advanced-content">
          <ElDescriptions :column="2" border size="small">
            <ElDescriptionsItem label="任务 ID">
              <span class="sf-mono">{{ row.taskId }}</span>
            </ElDescriptionsItem>
            <ElDescriptionsItem v-if="row.assignmentId" label="分配编号">{{ row.assignmentId }}</ElDescriptionsItem>
            <ElDescriptionsItem label="场景与模型">{{ row.scenario }}</ElDescriptionsItem>
            <ElDescriptionsItem label="配置版本">
              <span class="sf-mono">v{{ row.version }}</span>
            </ElDescriptionsItem>
            <ElDescriptionsItem label="运行阶段 / PID">
              <span class="sf-mono">
                {{ row.phase || '—' }}
                <template v-if="row.workerPid"> · PID {{ row.workerPid }}</template>
              </span>
            </ElDescriptionsItem>
            <ElDescriptionsItem label="配置摘要">
              <span class="sf-mono">{{ row.digestShort }}</span>
            </ElDescriptionsItem>
            <ElDescriptionsItem label="运行 ID" :span="2">
              <span class="sf-mono">{{ row.runId || '—' }}</span>
            </ElDescriptionsItem>
          </ElDescriptions>
          <div>
            <ElButton
              size="small"
              :icon="CopyDocument"
              @click="copyValue(row.specJson, '已复制脱敏配置')"
            >
              复制 JSON
            </ElButton>
          </div>
          <pre class="sf-code-pre">{{ row.specJson }}</pre>
        </div>
      </details>
    </div>
    <template v-if="row && canRemove" #footer>
      <ElButton type="danger" link :disabled="busy" @click="emit('remove', row)">删除任务</ElButton>
    </template>
  </ElDrawer>
</template>

<style scoped>
.metrics { padding: 14px; background: var(--sf-surface-subtle); border-radius: var(--sf-radius-md); }
.metrics .sf-section-head { margin-bottom: 4px; }
.binding {
  display: grid;
  gap: 5px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--sf-border);
  font-variant-numeric: tabular-nums;
}
.binding small { color: var(--sf-text-secondary); font-size: 12px; }
.spec-drawer {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.spec-advanced > summary {
  cursor: pointer;
  font-size: 13px;
}

.spec-advanced-content {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 12px;
}
</style>

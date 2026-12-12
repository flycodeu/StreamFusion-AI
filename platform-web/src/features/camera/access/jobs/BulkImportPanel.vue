<script setup lang="ts">
import { useCameraDialogDismiss } from '../../components/useCameraDialogDismiss'
import { useAccessAdapters } from '../../model/useDeviceAdapters'
import {
  accessJobLabel,
  accessJobMessage,
  accessMethodLabel,
  importItemMessage,
} from '../model/presentation'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElTable,
  ElTableColumn,
  ElTag,
} from 'element-plus'
import * as api from '../api/api'
import type { AccessJob, BulkImportImpact, BulkImportInput, ImportItem } from '../api/types'
import RequestError from '../../../../components/feedback/RequestError.vue'
import StandardPagination from '../../../../components/table/StandardPagination.vue'
import HelpTip from '../../../../components/ui/HelpTip.vue'
import { usePageScope } from '../../../../composables/usePageScope'
import { isRequestRejected, useCreateRequest } from '../../model/forms'
import { formatDateTime } from '../../../../utils/dateTime'

const accessAdapters = useAccessAdapters()
const props = withDefaults(
  defineProps<{ initialJob: AccessJob; groupId?: string | null; closeLabel?: string }>(),
  { closeLabel: '完成' },
)
const emit = defineEmits<{
  close: []
  back: []
  job: [job: AccessJob]
  retry: [job: AccessJob]
  starting: []
}>()
const captureScope = usePageScope(),
  job = ref(props.initialJob),
  impact = ref<BulkImportImpact | null>(null),
  error = ref<unknown>(null)
const busy = ref(false),
  refreshing = ref(false),
  paused = ref(false),
  failuresOpen = ref(false),
  failurePage = ref(1),
  failureTotal = ref(0),
  failures = ref<ImportItem[]>([]),
  failuresError = ref<unknown>(null),
  failuresLoading = ref(false)
const confirmed = shallowRef<BulkImportInput | null>(null)
const creation = useCreateRequest<BulkImportInput & { confirmation: string }>()
const started = computed(() => job.value.kind === 'BULK_IMPORT')
const running = computed(() => started.value && ['QUEUED', 'RUNNING'].includes(job.value.status))
const limitReached = computed(() => job.value.diagnostic?.reasonCode === 'IMPORT_LIMIT_REACHED')
const canRetry = computed(
  () =>
    started.value &&
    !running.value &&
    job.value.status !== 'SUCCEEDED' &&
    !limitReached.value &&
    !!job.value.sourceId &&
    !!job.value.sourceVersion,
)
useCameraDialogDismiss(() => busy.value || !!creation.pending.value)
let timer: ReturnType<typeof globalThis.setTimeout> | undefined,
  sequence = 0,
  failureSequence = 0,
  reads = 0
function stopPolling() {
  if (timer) globalThis.clearTimeout(timer)
  timer = undefined
}
function accept(value: AccessJob) {
  job.value = value
  emit('job', value)
}
function schedule() {
  stopPolling()
  if (running.value && ++reads < 600) timer = globalThis.setTimeout(() => void refresh(), 3000)
  else if (running.value) paused.value = true
}
async function preview() {
  if (busy.value) return
  const active = captureScope()
  busy.value = true
  error.value = null
  try {
    const input = { version: job.value.version, groupId: props.groupId ?? null }
    const value = await api.previewBulkImport(job.value.jobId, input)
    if (active()) {
      impact.value = value
      confirmed.value = input
    }
  } catch (cause) {
    if (active()) error.value = cause
  } finally {
    if (active()) busy.value = false
  }
}
async function start() {
  if (busy.value || !impact.value || !confirmed.value) return
  const active = captureScope()
  busy.value = true
  error.value = null
  emit('starting')
  try {
    const value = await api.startBulkImport(
      job.value.jobId,
      creation.capture({ ...confirmed.value, confirmation: impact.value.confirmation }),
    )
    if (!active()) return
    accept(value)
    creation.reset()
    impact.value = null
    confirmed.value = null
    schedule()
  } catch (cause) {
    if (active()) {
      error.value = cause
      if (isRequestRejected(cause)) {
        creation.reset()
        impact.value = null
        confirmed.value = null
      }
    }
  } finally {
    if (active()) busy.value = false
  }
}
async function refresh() {
  if (refreshing.value || busy.value) return
  const active = captureScope(),
    current = ++sequence
  refreshing.value = true
  error.value = null
  stopPolling()
  try {
    const value = await api.getAccessJob(job.value.jobId)
    if (!active() || current !== sequence) return
    accept(value)
    paused.value = false
    schedule()
  } catch (cause) {
    if (active() && current === sequence) {
      error.value = cause
      paused.value = true
    }
  } finally {
    if (active() && current === sequence) refreshing.value = false
  }
}
async function cancel() {
  if (busy.value || !running.value) return
  const active = captureScope()
  sequence++
  stopPolling()
  refreshing.value = false
  busy.value = true
  error.value = null
  try {
    const value = await api.cancelAccessJob(job.value.jobId)
    if (active()) {
      accept(value)
      schedule()
    }
  } catch (cause) {
    if (active()) {
      error.value = cause
      paused.value = true
    }
  } finally {
    if (active()) busy.value = false
  }
}
async function loadFailures() {
  const active = captureScope(),
    current = ++failureSequence
  failuresLoading.value = true
  failuresOpen.value = true
  failuresError.value = null
  try {
    const value = await api.getImportItems(job.value.jobId, {
      page: failurePage.value,
      size: 20,
      status: 'FAILED',
    })
    if (active() && current === failureSequence) {
      failures.value = value.items
      failureTotal.value = value.total
    }
  } catch (cause) {
    if (active() && current === failureSequence) failuresError.value = cause
  } finally {
    if (active() && current === failureSequence) failuresLoading.value = false
  }
}
onMounted(() => {
  if (started.value) void refresh()
  else void preview()
})
onBeforeUnmount(() => {
  sequence++
  failureSequence++
  stopPolling()
  creation.reset()
})
</script>
<template>
  <section class="bulk-import-panel">
    <RequestError
      v-if="!creation.pending.value"
      :error="error"
      :action="started ? '更新导入进度' : '确认导入范围'"
    />
    <template v-if="!started">
      <div class="bulk-heading">
        <h3>整批导入平台目录</h3>
        <HelpTip content="已有相机保留原分组，导入完成后可在相机列表查看。" label="整批导入说明" />
      </div>
      <ElDescriptions v-if="impact" :column="2" border>
        <ElDescriptionsItem label="范围"
          >全部目录，共 {{ impact.declaredTotal ?? '待统计' }} 个资源</ElDescriptionsItem
        >
        <ElDescriptionsItem label="目标分组">{{ impact.groupPath || '待归档' }}</ElDescriptionsItem>
        <ElDescriptionsItem label="分组授权"
          >{{ impact.affectedUserCount }} 个账户</ElDescriptionsItem
        >
        <ElDescriptionsItem label="本次上限">{{ impact.maxItems }} 个资源</ElDescriptionsItem>
      </ElDescriptions>
      <ElAlert
        v-if="creation.pending.value && !busy"
        type="warning"
        :closable="false"
        title="暂时无法确认导入是否开始，请继续上次导入。"
      />
      <div class="panel-actions">
        <ElButton :disabled="busy || !!creation.pending.value" @click="emit('back')"
          >返回选择</ElButton
        >
        <ElButton v-if="!impact" :loading="busy" @click="preview">重新检查</ElButton>
        <ElButton v-else type="primary" :loading="busy" @click="start">{{
          creation.pending.value ? '继续上次导入' : '确认整批导入'
        }}</ElButton>
      </div>
    </template>
    <template v-else>
      <div class="progress-heading">
        <h3>{{ accessJobLabel(job) }}</h3>
        <ElTag effect="plain">{{ accessMethodLabel(job.method, accessAdapters) }}</ElTag>
      </div>
      <template v-if="job.bulk">
        <p class="progress-count">
          已处理 <strong>{{ job.bulk.processedCount }}</strong
          ><span v-if="job.bulk.total != null"> / {{ job.bulk.total }}</span> 个资源 · 第
          {{ job.bulk.pageNumber }} 页
        </p>
        <progress
          v-if="job.bulk.total && running"
          :value="job.bulk.processedCount"
          :max="job.bulk.total"
          aria-label="导入进度"
        />
        <dl class="import-counts">
          <div>
            <dt>新增通道</dt>
            <dd>{{ job.bulk.createdCount }}</dd>
          </div>
          <div>
            <dt>复用通道</dt>
            <dd>{{ job.bulk.existingCount }}</dd>
          </div>
          <div>
            <dt>失败资源</dt>
            <dd>{{ job.bulk.failedCount }}</dd>
          </div>
          <div>
            <dt>目录重复</dt>
            <dd>{{ job.bulk.duplicateCount }}</dd>
          </div>
        </dl>
      </template>
      <ElAlert
        v-if="job.diagnostic && !limitReached && job.diagnostic.reasonCode !== 'CANCELLED_BY_USER'"
        type="warning"
        :closable="false"
        :title="accessJobMessage(job)"
      />
      <p v-if="running" class="panel-note">关闭窗口后继续导入，可从“导入任务”查看。</p>
      <p v-else-if="limitReached" class="panel-note">
        已达到本次整批导入上限，已成功的相机已保留。重新执行仍从首页开始，不会续传剩余目录。
      </p>
      <p v-else-if="job.status !== 'SUCCEEDED'" class="panel-note">
        已成功的相机已保留。重试会重新读取目录并匹配已有相机。
      </p>
      <p v-if="paused" class="panel-note">自动查询已暂停，请刷新状态。</p>
      <details class="panel-note">
        <summary>任务信息</summary>
        <p>{{ job.jobId }}</p>
        <p>执行期限 {{ formatDateTime(job.expiresAt) }}</p>
        <p v-if="job.diagnostic">
          {{ job.diagnostic.reasonCode }} · {{ job.diagnostic.originTraceId }}
        </p>
      </details>
      <ElButton
        v-if="job.bulk?.failedCount"
        link
        type="primary"
        :loading="failuresLoading"
        @click="loadFailures"
        >失败明细（{{ job.bulk.failedCount }}）</ElButton
      >
      <template v-if="failuresOpen">
        <RequestError
          v-if="failuresError"
          :error="failuresError"
          action="加载失败明细"
          @retry="loadFailures"
        />
        <ElTable v-else-if="!failuresLoading" :data="failures" row-key="id" border
          ><ElTableColumn label="相机" min-width="170"
            ><template #default="{ row }">{{ row.name || '未命名相机' }}</template></ElTableColumn
          ><ElTableColumn prop="pageNumber" label="目录页" width="90" /><ElTableColumn
            label="原因"
            min-width="160"
          >
            <template #default="{ row }">
              {{ importItemMessage(row.reasonCode) }}
              <details v-if="row.reasonCode || !row.name" class="panel-note">
                <summary>排查信息</summary>
                <span v-if="!row.name">相机编号 {{ row.externalKey }} · </span>{{ row.reasonCode }}
              </details>
            </template>
          </ElTableColumn>
        </ElTable>
        <StandardPagination
          v-if="!failuresError && failureTotal > 0"
          v-model:page="failurePage"
          :size="20"
          :total="failureTotal"
          small
          layout="total, prev, pager, next"
          @change="loadFailures"
        />
      </template>
      <div class="panel-actions">
        <ElButton :loading="refreshing" :disabled="busy" @click="refresh">刷新状态</ElButton
        ><ElButton v-if="running" :loading="busy" @click="cancel">取消导入</ElButton
        ><ElButton v-if="canRetry" :disabled="busy" @click="emit('retry', job)"
          >重新读取并重试</ElButton
        ><ElButton type="primary" :disabled="busy" @click="emit('close')">{{
          closeLabel
        }}</ElButton>
      </div>
    </template>
  </section>
</template>
<style scoped>
.bulk-heading {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}
.bulk-heading h3 {
  margin: 0;
  font-size: var(--sf-fs-section);
}
.bulk-import-panel h3 {
  margin: 0 0 16px;
  font-size: var(--sf-fs-section);
}
.progress-heading {
  display: flex;
  align-items: center;
  gap: 12px;
}
.progress-heading h3 {
  margin: 0;
}
.progress-count {
  font-size: var(--sf-fs-section);
}
.progress-count strong {
  font-size: var(--sf-fs-kpi);
  font-variant-numeric: tabular-nums;
}
.bulk-import-panel progress {
  width: 100%;
  height: 8px;
  accent-color: var(--sf-primary);
}
.import-counts {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 12px;
  margin: 20px 0;
}
.import-counts > div {
  padding: 14px 16px;
  border: 1px solid var(--sf-border);
  background: var(--sf-surface-subtle);
  border-radius: var(--sf-radius-md);
}
.import-counts dt {
  color: var(--sf-text-secondary);
  font-size: var(--sf-fs-sub);
}
.import-counts dd {
  margin: 5px 0 0;
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-kpi);
  font-variant-numeric: tabular-nums;
}
.panel-note {
  font-size: var(--sf-fs-sub);
  color: var(--sf-text-secondary);
  line-height: 1.6;
}
.panel-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 24px;
}
.panel-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.bulk-import-panel :deep(.el-pagination) {
  margin-top: 14px;
}
</style>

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
  vLoading,
} from 'element-plus'
import { CopyDocument, Refresh } from '@element-plus/icons-vue'
import { errorText, requestJson } from '../../api/client'
import { copyValue } from '../resources/format'

interface LocalTaskItem {
  assignmentId: string
  version: number
  taskId: string
  instance: string
  digest: string
  digestShort: string
  scenario: string
  desiredState: string
  actualState: string
  phase?: string
  runId?: string | null
  workerPid?: number | null
  leaseUntil?: string | null
  reasonCode?: string | null
  message?: string | null
  specJson: string
}

const items = ref<LocalTaskItem[]>([])
const total = ref(0)
const loading = ref(false)
const error = ref('')
const selected = ref<LocalTaskItem | null>(null)
let seq = 0

function runStateLabel(state: string): string {
  switch (state) {
    case 'RUNNING':
      return '运行中'
    case 'CONNECTING':
      return '连接中'
    case 'PREPARING':
      return '启动中'
    case 'RECONNECTING':
      return '重试恢复'
    case 'DEGRADED':
      return '降级运行'
    case 'STOPPING':
      return '停止中'
    case 'STOPPED':
      return '已停止'
    case 'FAILED':
      return '运行异常'
    default:
      return state || '待启动'
  }
}

function runStateTone(state: string): 'success' | 'primary' | 'warning' | 'danger' | 'info' {
  switch (state) {
    case 'RUNNING':
      return 'success'
    case 'CONNECTING':
    case 'PREPARING':
      return 'primary'
    case 'RECONNECTING':
    case 'DEGRADED':
      return 'warning'
    case 'FAILED':
      return 'danger'
    default:
      return 'info'
  }
}

function failureAdvice(reasonCode: string | null | undefined): string {
  switch (reasonCode) {
    case 'STREAM_FORBIDDEN':
      return '节点未获平台允许接收含鉴权码流，请在平台节点编辑页启用或移除摄像头账密后重试。'
    case 'CAPACITY_EXCEEDED':
      return '节点已达并发软上限或 CPU/内存水位阈值，请停止空闲任务或扩容并发上限。'
    case 'INSUFFICIENT_VRAM':
      return '节点显卡可用显存低于安全阈值，请释放显存占用或调整最小剩余显存参数。'
    case 'WORKER_STALLED':
      return 'Worker 心跳超时已被看门狗熔断，请查看运行日志定位解码或推理阻塞。'
    case 'INVALID_SPEC':
      return '任务参数或快照校验未通过，请在平台侧检查场景配置后重新发布。'
    default:
      return 'Worker 进程异常退出且超过重试次数，请查看节点与 Runtime 运行日志。'
  }
}

async function load(): Promise<void> {
  const token = ++seq
  loading.value = true
  error.value = ''
  try {
    const res = await requestJson<{ items: LocalTaskItem[]; total: number }>('/node/api/tasks/')
    if (token !== seq) return
    items.value = res.items
    total.value = res.total
  } catch (err) {
    if (token !== seq) return
    error.value = errorText(err, '读取节点任务失败')
  } finally {
    if (token === seq) {
      loading.value = false
    }
  }
}

onMounted(() => void load())
</script>

<template>
  <div class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <span class="sf-section-title">本地任务收件箱</span>
        <span class="sf-count-pill">共 {{ total }} 条</span>
      </div>
      <div class="sf-toolbar-group">
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load">刷新</ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />

    <section class="sf-card">
      <ElTable
        v-loading="loading"
        :data="items"
        border
        :row-key="(r: LocalTaskItem) => `${r.assignmentId}-${r.version}`"
        style="width: 100%"
      >
        <template #empty>
          <ElEmpty :image-size="64" description="当前节点收件箱暂无已落库任务" />
        </template>
        <ElTableColumn label="任务 ID" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ (row as LocalTaskItem).taskId }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="分配 ID" min-width="145" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ (row as LocalTaskItem).assignmentId }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="版本" width="76" align="center">
          <template #default="{ row }">
            <span class="sf-mono">v{{ (row as LocalTaskItem).version }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="分析场景" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <ElTag size="small" effect="plain">{{ (row as LocalTaskItem).scenario }}</ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn prop="desiredState" label="期望状态" min-width="136" />
        <ElTableColumn label="执行状态" min-width="145">
          <template #default="{ row }">
            <div class="run-state-cell">
              <ElTag
                size="small"
                :type="runStateTone((row as LocalTaskItem).actualState)"
                effect="plain"
              >
                {{ runStateLabel((row as LocalTaskItem).actualState) }}
              </ElTag>
              <span v-if="(row as LocalTaskItem).phase" class="run-sub sf-mono">
                {{ (row as LocalTaskItem).phase }}
                <template v-if="(row as LocalTaskItem).workerPid">
                  · PID {{ (row as LocalTaskItem).workerPid }}
                </template>
              </span>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn label="运行 ID" min-width="126" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{
              (row as LocalTaskItem).runId ? (row as LocalTaskItem).runId!.slice(0, 8) : '—'
            }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="操作" width="108" fixed="right" align="center">
          <template #default="{ row }">
            <ElButton link type="primary" @click="selected = row as LocalTaskItem">
              查看详情
            </ElButton>
          </template>
        </ElTableColumn>
      </ElTable>
    </section>

    <ElDrawer
      :model-value="Boolean(selected)"
      :title="`任务配置与运行状态 · ${selected?.taskId ?? ''}`"
      size="min(660px, 94vw)"
      destroy-on-close
      @close="selected = null"
    >
      <div v-if="selected" class="spec-drawer">
        <ElAlert
          v-if="selected.reasonCode"
          type="error"
          show-icon
          :closable="false"
          :title="`运行异常（${selected.reasonCode}）`"
          :description="`${selected.message ? `${selected.message}。` : ''}${failureAdvice(selected.reasonCode)}`"
        />
        <ElDescriptions :column="2" border size="small">
          <ElDescriptionsItem label="分配 ID">
            <span class="sf-mono">{{ selected.assignmentId }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="发布版本">
            <span class="sf-mono">v{{ selected.version }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="期望状态">
            {{ selected.desiredState }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="运行状态">
            <ElTag size="small" :type="runStateTone(selected.actualState)" effect="plain">
              {{ runStateLabel(selected.actualState) }}
            </ElTag>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="运行阶段 / PID">
            <span class="sf-mono">
              {{ selected.phase || '—' }}
              <template v-if="selected.workerPid"> · PID {{ selected.workerPid }}</template>
            </span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="租约截止">
            <span class="sf-mono">{{ selected.leaseUntil || '—' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="运行 ID" :span="2">
            <span class="sf-mono">{{ selected.runId || '—' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem v-if="selected.reasonCode || selected.message" label="异常详情" :span="2">
            <span class="sf-mono">
              {{ selected.reasonCode || '—' }}
              <template v-if="selected.message"> · {{ selected.message }}</template>
            </span>
          </ElDescriptionsItem>
        </ElDescriptions>
        <div class="spec-meta">
          <span>配置摘要：<strong class="sf-mono">{{ selected.digestShort }}</strong></span>
          <ElButton
            size="small"
            :icon="CopyDocument"
            @click="copyValue(selected.specJson, '已复制脱敏配置')"
          >
            复制 JSON
          </ElButton>
        </div>
        <pre class="sf-code-pre">{{ selected.specJson }}</pre>
      </div>
    </ElDrawer>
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

.spec-drawer {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.spec-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 13px;
}
</style>

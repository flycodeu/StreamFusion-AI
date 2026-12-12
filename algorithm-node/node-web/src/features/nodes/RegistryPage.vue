<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDescriptions,
  ElDescriptionsItem,
  ElEmpty,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import { fmtDateTime } from '../resources/format'
import { scenarioNameOnly } from '../tasks/localTypes'
import ErrorDetails from '../../components/ErrorDetails.vue'
import { Refresh } from '@element-plus/icons-vue'
import { errorText, requestJson } from '../../api/client'

interface SourceRecord {
  sourceKey: string
  nodeId: string
  address: string
  firstConnectedAt: string
  lastSyncAt: string
}

interface ModelItem {
  code: string
  name: string
  scenarios: string[]
}

interface RegistryPayload {
  node: {
    id: string
    name: string
    host: string
    port: number
    platform: string
    scenarios: Record<string, string>
  }
  sources: SourceRecord[]
  page: number
  hasPrevious: boolean
  hasNext: boolean
  capability: {
    runtimeState: string
    models: ModelItem[] | null
    runningTasks: number | null
    sampledAtDisplay: string
  } | null
  assignmentCounts: { pendingSync: number; accepted: number; running: number } | null
  sync: {
    reportStatus: string
    connectionState: string | null
    reportedAt: string | null
    readError: string | null
    reportError: string | null
    registered: boolean
    instanceId: string
    revision: number | null
    lastSyncAt: string | null
    lastError: string | null
    retrySeconds: number | null
  }
}

const connectionLabels: Record<string, string> = {
  ONLINE: '在线',
  OFFLINE: '离线',
  PENDING: '待接入',
}
const reportLabels: Record<string, string> = {
  PENDING: '待上报',
  CURRENT: '已同步',
  REJECTED: '上报被拒',
  STALE: '上报已过期',
  LOCAL: '本机数据',
  UNKNOWN: '无法确认',
}

const data = ref<RegistryPayload | null>(null)
const page = ref(1)
const loading = ref(false)
const requestError = ref<unknown>()
const error = ref('')

let loadSeq = 0

async function load(targetPage = page.value): Promise<void> {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await requestJson<RegistryPayload>('/node/api/nodes/registry/', {
      params: { page: targetPage },
    })
    if (seq !== loadSeq) return
    data.value = res
    page.value = targetPage
  } catch (err) {
    if (seq !== loadSeq) return
    requestError.value = err
    error.value = data.value
      ? '更新失败，正在显示上次读取的接入状态。'
      : errorText(err, '暂时无法读取接入状态，请刷新重试。')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

onMounted(() => void load(1))
</script>

<template>
  <div class="content-page">
    <div class="sf-toolbar-card">
      <div class="sf-toolbar-group">
        <span class="sf-section-title">{{ data?.node.name || '平台接入' }}</span>
        <ElTag
          v-if="data"
          size="small"
          effect="plain"
          :type="data.sync.connectionState === 'ONLINE' ? 'success' : 'info'"
        >
          {{
            connectionLabels[data.sync.connectionState ?? ''] ??
            (data.node.platform ? '连接待确认' : '单机模式')
          }}
        </ElTag>
      </div>
      <div class="sf-toolbar-group">
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load()">刷新</ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <ErrorDetails v-if="error" :error="requestError" subject="平台接入" />
    <template v-if="data">
      <ElAlert
        v-if="data.sync.lastError || data.sync.reportError || data.sync.readError"
        :title="
          (data.sync.lastError
            ? '与平台同步失败'
            : data.sync.reportError
              ? '未能上报节点能力'
              : '暂时无法确认平台状态') +
          (data.sync.retrySeconds
            ? '，将在 ' + data.sync.retrySeconds + ' 秒后重试。'
            : '，请刷新查看或联系管理员。')
        "
        type="warning"
        show-icon
        :closable="false"
      />
      <section v-loading="loading" class="sf-card">
        <ElDescriptions :column="2" border size="small">
          <ElDescriptionsItem label="能力上报">
            <ElTag
              size="small"
              :type="data.sync.reportStatus === 'CURRENT' ? 'success' : 'info'"
              effect="plain"
            >
              {{ reportLabels[data.sync.reportStatus] ?? '无法确认' }}
            </ElTag>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="平台最近接收">{{
            fmtDateTime(data.sync.reportedAt)
          }}</ElDescriptionsItem>
          <ElDescriptionsItem label="最近同步">{{
            fmtDateTime(data.sync.lastSyncAt)
          }}</ElDescriptionsItem>
          <ElDescriptionsItem label="检测服务">
            <ElTag
              size="small"
              :type="data.capability?.runtimeState === 'ONLINE' ? 'success' : 'warning'"
              effect="plain"
            >
              {{
                data.capability?.runtimeState === 'ONLINE'
                  ? '在线'
                  : data.capability?.runtimeState === 'UNAVAILABLE'
                    ? '不可达'
                    : '—'
              }}
            </ElTag>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="已分配任务">
            {{
              data.assignmentCounts
                ? data.assignmentCounts.pendingSync +
                  data.assignmentCounts.accepted +
                  data.assignmentCounts.running
                : '—'
            }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="运行任务 / 采集时间">
            {{ data.capability?.runningTasks ?? '—' }} ·
            {{ data.capability?.sampledAtDisplay ?? '—' }}
          </ElDescriptionsItem>
        </ElDescriptions>
      </section>
      <details class="sf-card">
        <summary>设备详情</summary>
        <ElDescriptions :column="1" border size="small">
          <ElDescriptionsItem label="节点 ID">
            <span class="sf-mono">{{ data.node.id || '未配置' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="监听地址">
            <span class="sf-mono">{{ data.node.host }}:{{ data.node.port }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="平台地址">
            <span class="sf-mono">{{ data.node.platform || '单机模式（未配置平台地址）' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem :label="`声明场景（${Object.keys(data.node.scenarios).length}）`">
            <div v-if="Object.keys(data.node.scenarios).length" class="tag-list">
              <ElTag
                v-for="(rev, code) in data.node.scenarios"
                :key="code"
                size="small"
                effect="plain"
              >
                <span class="sf-mono">{{ code }}</span> · {{ rev }}
              </ElTag>
            </div>
            <span v-else class="sf-section-sub">未声明场景</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="实例标识">{{
            data.sync.instanceId || '—'
          }}</ElDescriptionsItem>
          <ElDescriptionsItem label="分配版本">{{ data.sync.revision ?? '—' }}</ElDescriptionsItem>
        </ElDescriptions>
      </details>
      <section v-loading="loading" class="sf-card">
        <div class="sf-section-head">
          <h2 class="sf-section-title">
            模型清单（{{ data?.capability?.models?.length ?? '—' }}）
          </h2>
        </div>
        <ElTable
          v-if="data?.capability?.models?.length"
          :data="data.capability.models"
          border
          size="small"
          style="width: 100%"
        >
          <ElTableColumn prop="name" label="模型名称" min-width="150" />
          <ElTableColumn label="模型编码" min-width="150">
            <template #default="{ row }">
              <span class="sf-mono">{{ (row as ModelItem).code }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="支持场景" min-width="220">
            <template #default="{ row }">
              <div class="tag-list">
                <ElTag
                  v-for="sc in (row as ModelItem).scenarios"
                  :key="sc"
                  size="small"
                  effect="plain"
                >
                  {{ scenarioNameOnly(sc) }}
                </ElTag>
              </div>
            </template>
          </ElTableColumn>
        </ElTable>
        <ElEmpty
          v-else
          :image-size="48"
          :description="
            !data?.capability || data.capability.models === null ? '暂未收到模型信息' : '模型 0 个'
          "
        />
      </section>

      <section v-loading="loading" class="sf-card">
        <div class="sf-section-head">
          <h2 class="sf-section-title">已接入平台记录</h2>
        </div>
        <ElTable :data="data?.sources ?? []" border size="small" style="width: 100%">
          <template #empty>
            <ElEmpty :image-size="48" description="尚无平台接入记录" />
          </template>
          <ElTableColumn label="平台地址" min-width="220" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="sf-mono">{{ (row as SourceRecord).address }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn label="节点 ID" min-width="130">
            <template #default="{ row }">
              <span class="sf-mono">{{ (row as SourceRecord).nodeId }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn prop="firstConnectedAt" label="首次接入时间" width="175" />
          <ElTableColumn prop="lastSyncAt" label="最近同步时间" width="175" />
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
    </template>
  </div>
</template>

<style scoped>
summary {
  cursor: pointer;
  color: var(--sf-primary);
}
details[open] summary {
  margin-bottom: 12px;
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
</style>

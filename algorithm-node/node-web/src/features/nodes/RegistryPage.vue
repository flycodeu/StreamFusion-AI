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

const connectionLabels: Record<string, string> = { ONLINE: '在线', OFFLINE: '离线', PENDING: '待接入' }
const reportLabels: Record<string, string> = {
  PENDING: '待上报', CURRENT: '已同步', REJECTED: '上报被拒', STALE: '上报已过期',
  LOCAL: '本机数据', UNKNOWN: '无法确认',
}

const data = ref<RegistryPayload | null>(null)
const page = ref(1)
const loading = ref(false)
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
    error.value = errorText(err, '读取平台接入状态失败')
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
        <span class="sf-section-title">平台接入与能力同步</span>
        <ElTag
          v-if="data"
          size="small"
          effect="plain"
          :type="data.sync.connectionState === 'ONLINE' ? 'success' : 'info'"
        >
          {{ connectionLabels[data.sync.connectionState ?? ''] ?? (data.node.platform ? '连接待确认' : '单机模式') }}
        </ElTag>
      </div>
      <div class="sf-toolbar-group">
        <ElButton size="small" :icon="Refresh" :loading="loading" @click="load()">刷新</ElButton>
      </div>
    </div>

    <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <ElAlert
      v-if="data?.sync.lastError"
      :title="`最近同步异常：${data.sync.lastError}${data.sync.retrySeconds ? `（${data.sync.retrySeconds} 秒后重试）` : ''}`"
      type="warning"
      show-icon
      :closable="false"
    />

    <ElAlert v-if="data?.sync.reportError || data?.sync.readError"
      :title="[data.sync.reportError, data.sync.readError].filter(Boolean).join(' · ')"
      type="warning" show-icon :closable="false" />
    <div v-loading="loading" class="summary-grid">
      <section class="sf-card">
        <div class="sf-section-head">
          <h2 class="sf-section-title">节点配置身份</h2>
        </div>
        <ElDescriptions v-if="data" :column="1" border size="small">
          <ElDescriptionsItem label="节点 ID">
            <span class="sf-mono">{{ data.node.id || '未配置' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="节点名称">{{ data.node.name || '—' }}</ElDescriptionsItem>
          <ElDescriptionsItem label="监听地址">
            <span class="sf-mono">{{ data.node.host }}:{{ data.node.port }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="平台地址">
            <span class="sf-mono">{{ data.node.platform || '单机模式（未配置平台地址）' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem :label="`声明场景（${Object.keys(data.node.scenarios).length}）`">
            <div v-if="Object.keys(data.node.scenarios).length" class="tag-list">
              <ElTag v-for="(rev, code) in data.node.scenarios" :key="code" size="small" effect="plain">
                <span class="sf-mono">{{ code }}</span> · {{ rev }}
              </ElTag>
            </div>
            <span v-else class="sf-section-sub">未声明场景</span>
          </ElDescriptionsItem>
        </ElDescriptions>
      </section>

      <section class="sf-card">
        <div class="sf-section-head">
          <h2 class="sf-section-title">同步与 Runtime 摘要</h2>
        </div>
        <ElDescriptions v-if="data" :column="1" border size="small">
          <ElDescriptionsItem label="能力上报">
            <ElTag size="small" :type="data.sync.reportStatus === 'CURRENT' ? 'success' : 'info'" effect="plain">
              {{ reportLabels[data.sync.reportStatus] ?? '无法确认' }}
            </ElTag>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="平台最近接收">{{ data.sync.reportedAt?.replace('T', ' ') ?? '—' }}</ElDescriptionsItem>
          <ElDescriptionsItem label="实例标识">
            <span class="sf-mono">{{ data.sync.instanceId || '—' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="分配修订 / 最近同步">
            {{ data.sync.revision ?? '—' }} · {{ data.sync.lastSyncAt || '—' }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="Runtime 状态">
            <ElTag
              size="small"
              :type="data.capability?.runtimeState === 'ONLINE' ? 'success' : 'warning'"
              effect="plain"
            >
              {{ data.capability?.runtimeState === 'ONLINE' ? '在线' : data.capability?.runtimeState === 'UNAVAILABLE' ? '不可达' : '—' }}
            </ElTag>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="已分配任务">
            {{ data.assignmentCounts ? data.assignmentCounts.pendingSync + data.assignmentCounts.accepted + data.assignmentCounts.running : '—' }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="运行任务 / 采集时间">
            {{ data.capability?.runningTasks ?? '—' }} · {{ data.capability?.sampledAtDisplay ?? '—' }}
          </ElDescriptionsItem>
        </ElDescriptions>
      </section>
    </div>

    <section v-loading="loading" class="sf-card">
      <div class="sf-section-head">
        <h2 class="sf-section-title">模型清单（{{ data?.capability?.models?.length ?? '—' }}）</h2>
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
              <ElTag v-for="sc in (row as ModelItem).scenarios" :key="sc" size="small" effect="plain">
                {{ sc }}
              </ElTag>
            </div>
          </template>
        </ElTableColumn>
      </ElTable>
      <ElEmpty
        v-else
        :image-size="48"
        :description="
          !data?.capability || data.capability.models === null
            ? 'Runtime 离线或模型暂未上报'
            : '模型 0 个'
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
  </div>
</template>

<style scoped>
.summary-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

@media (max-width: 960px) {
  .summary-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>

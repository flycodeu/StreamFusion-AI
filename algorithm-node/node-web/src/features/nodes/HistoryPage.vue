<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  ElAlert,
  ElButton,
  ElDrawer,
  ElEmpty,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import { CopyDocument, Refresh } from '@element-plus/icons-vue'
import { errorText, requestJson, requestText } from '../../api/client'
import { copyValue } from '../resources/format'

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
}

interface HistoryPayload {
  items: HistoryRow[]
  page: number
  hasPrevious: boolean
  hasNext: boolean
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
        <ElTableColumn label="来源平台" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ (row as HistoryRow).originAddress }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="任务 ID" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ (row as HistoryRow).taskId }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="分配 ID" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ (row as HistoryRow).assignmentId }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="版本 / 纪元" width="120" align="center">
          <template #default="{ row }">
            <span class="sf-mono">
              v{{ (row as HistoryRow).version }} / e{{ (row as HistoryRow).epoch }}
            </span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="状态" width="110" align="center">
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
        <ElTableColumn prop="receivedAt" label="接收时间" width="172" />
        <ElTableColumn label="停止时间" width="172">
          <template #default="{ row }">
            {{ (row as HistoryRow).stoppedAt || '—' }}
          </template>
        </ElTableColumn>
        <ElTableColumn label="操作" width="108" fixed="right" align="center">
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
      :title="`历史任务快照 · ${specRow?.taskId ?? ''}`"
      size="min(640px, 94vw)"
      destroy-on-close
      @close="specRow = null"
    >
      <div v-loading="specLoading" class="spec-drawer">
        <ElAlert v-if="specError" :title="specError" type="error" show-icon :closable="false" />
        <template v-else-if="specContent">
          <div class="spec-actions">
            <span class="sf-mono">
              v{{ specRow?.version }} · {{ specRow?.digestShort }}
            </span>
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
.spec-drawer {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 120px;
}

.spec-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
</style>

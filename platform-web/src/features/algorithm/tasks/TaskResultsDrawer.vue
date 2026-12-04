<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  ElButton,
  ElDrawer,
  ElEmpty,
  ElMessage,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import { CopyDocument, Refresh } from '@element-plus/icons-vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import { formatDateTime } from '../../../utils/dateTime'
import * as api from './api/api'
import type { Result } from './model'

const props = defineProps<{
  modelValue: boolean
  taskId?: string
  taskName?: string
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  showAll: []
}>()

const page = ref(1)
const size = ref(20)
const total = ref(0)
const rows = ref<Result[]>([])
const loading = ref(false)
const error = ref<unknown>(null)

const title = computed(() => (props.taskName ? `「${props.taskName}」检测结果` : '全部检测结果'))

async function load() {
  loading.value = true
  error.value = null
  try {
    const r = await api.results(page.value, props.taskId, size.value)
    rows.value = r.items
    total.value = r.total
  } catch (e) {
    error.value = e
  } finally {
    loading.value = false
  }
}

watch(
  [() => props.modelValue, () => props.taskId],
  ([open]) => {
    if (open) {
      page.value = 1
      void load()
    }
  },
  { immediate: true },
)

async function copy(text: string) {
  try {
    await globalThis.navigator.clipboard.writeText(text)
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败，请检查剪贴板权限')
  }
}
</script>

<template>
  <ElDrawer
    :model-value="modelValue"
    class="management-drawer"
    :title="title"
    size="min(980px, 96vw)"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="results-toolbar">
      <div class="results-toolbar__left">
        <span v-if="taskId" class="sf-count-pill">仅看当前任务</span>
        <ElButton v-if="taskId" link type="primary" size="small" @click="emit('showAll')">
          切换查看全部任务
        </ElButton>
      </div>
      <ElButton size="small" :icon="Refresh" :loading="loading" @click="load">刷新</ElButton>
    </div>

    <RequestError v-if="error" :error="error" />

    <ElTable v-loading="loading" :data="rows" border class="results-table">
      <template #empty>
        <ElEmpty
          :image-size="60"
          :description="taskId ? '此任务暂未产生检测结果' : '暂无检测结果'"
        />
      </template>

      <ElTableColumn prop="taskName" label="任务名称" min-width="160" show-overflow-tooltip />
      <ElTableColumn prop="cameraName" label="监控通道" min-width="150" show-overflow-tooltip />
      <ElTableColumn label="检测场景" min-width="130">
        <template #default="{ row }">
          <div>{{ row.scenarioName }}</div>
          <div class="table-secondary sf-mono">{{ row.scenarioCode }}</div>
        </template>
      </ElTableColumn>
      <ElTableColumn label="运行方式" width="105">
        <template #default="{ row }">
          <ElTag :type="row.runMode === 'SHADOW' ? 'info' : 'success'" effect="plain" size="small">
            {{ row.runMode === 'SHADOW' ? '试运行' : '正式' }}
          </ElTag>
        </template>
      </ElTableColumn>
      <ElTableColumn label="发现时间" min-width="160">
        <template #default="{ row }">{{ formatDateTime(row.observedAt) }}</template>
      </ElTableColumn>
      <ElTableColumn label="版本" width="75">
        <template #default="{ row }">
          <span class="sf-mono">v{{ row.taskVersion }}</span>
        </template>
      </ElTableColumn>
      <ElTableColumn label="事件标识" min-width="140">
        <template #default="{ row }">
          <button type="button" class="copy-inline sf-mono" @click="copy(row.eventId)">
            <span class="copy-inline__text">{{ row.eventId }}</span>
            <CopyDocument class="copy-inline__icon" />
          </button>
        </template>
      </ElTableColumn>
      <ElTableColumn label="证据引用" min-width="150">
        <template #default="{ row }">
          <button
            v-if="row.evidenceRef"
            type="button"
            class="copy-inline sf-mono"
            @click="copy(row.evidenceRef)"
          >
            <span class="copy-inline__text">{{ row.evidenceRef }}</span>
            <CopyDocument class="copy-inline__icon" />
          </button>
          <span v-else class="table-secondary">—</span>
        </template>
      </ElTableColumn>
    </ElTable>

    <div class="results-pagination">
      <StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load" />
    </div>
  </ElDrawer>
</template>

<style scoped>
.results-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}

.results-toolbar__left {
  display: flex;
  align-items: center;
  gap: 8px;
}

.results-table {
  flex: 1;
}

.copy-inline {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--sf-text-regular);
  cursor: pointer;
}

.copy-inline:hover {
  color: var(--sf-primary);
}

.copy-inline__text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.copy-inline__icon {
  width: 13px;
  height: 13px;
  flex-shrink: 0;
}

.results-pagination {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>

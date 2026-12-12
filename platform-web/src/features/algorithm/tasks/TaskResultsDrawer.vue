<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElButton, ElDrawer, ElImageViewer } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import ResultTable from '../results/ResultTable.vue'
import type { ResultTableRow } from '../results/model'
import * as api from './api/api'

const props = defineProps<{ modelValue: boolean; taskId?: string; taskName?: string }>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean]; showAll: [] }>()

const page = ref(1)
const size = ref(20)
const total = ref(0)
const rows = ref<ResultTableRow[]>([])
const imageUrl = ref<string | null>(null)
const { loading, error, run } = useAsyncLoader()
const title = computed(() => (props.taskName ? `「${props.taskName}」检测结果` : '全部检测结果'))

function load() {
  rows.value = []
  return run(
    () => api.results(page.value, props.taskId, size.value),
    (result) => {
      rows.value = result.items
      total.value = result.total
    },
  )
}

watch(
  [() => props.modelValue, () => props.taskId],
  ([open]) => {
    imageUrl.value = null
    if (open) {
      page.value = 1
      total.value = 0
      void load()
    }
  },
  { immediate: true },
)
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
      <ElButton v-if="taskId" link type="primary" @click="emit('showAll')">查看全部任务</ElButton>
      <ElButton v-if="!error" size="small" :icon="Refresh" :loading="loading" @click="load"
        >刷新</ElButton
      >
    </div>

    <ResultTable
      :rows="rows"
      :loading="loading"
      :empty-text="taskId ? '此任务暂未产生检测结果' : '暂无检测结果'"
      @open-image="imageUrl = $event.annotatedImageUrl"
    >
      <template v-if="error" #empty>
        <RequestError :error="error" action="加载检测结果" @retry="load" />
      </template>
    </ResultTable>

    <div v-if="!error && !loading" class="results-pagination">
      <StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load" />
    </div>
    <ElImageViewer
      v-if="imageUrl"
      :url-list="[imageUrl]"
      teleported
      hide-on-click-modal
      @close="imageUrl = null"
    />
  </ElDrawer>
</template>

<style scoped>
.results-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}

.results-toolbar > :last-child {
  margin-left: auto;
}

.results-pagination {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
</style>

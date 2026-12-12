<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  ElButton,
  ElDatePicker,
  ElFormItem,
  ElImageViewer,
  ElInput,
  ElOption,
  ElSelect,
} from 'element-plus'
import FilterBar from '../../../components/ui/FilterBar.vue'
import TablePanel from '../../../components/table/TablePanel.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { sessionState } from '../../../session/state'
import { searchResults } from './api'
import { allVisible, evidenceLabels, recentWeek, type ResultQuery, type ResultRow } from './model'
import ResultOptionSelect from './ResultOptionSelect.vue'
import ResultScopeTree from './ResultScopeTree.vue'
import ResultDetail from './ResultDetail.vue'
import ResultTable from './ResultTable.vue'

const defaults = () => ({
  range: recentWeek(),
  reasonCode: '',
  sourceNodeId: '',
  taskId: '',
  runMode: '',
  annotatedState: '',
  eventId: '',
})
const filters = ref(defaults())
const scope = ref(allVisible())
const advanced = ref(false)
const page = ref(1)
const size = ref(20)
const total = ref(0)
const rows = ref<ResultRow[]>([])
const opened = ref<string | null>(null)
const previewImageUrl = ref<string | null>(null)
const treeVersion = ref(0)
const { loading, error, run } = useAsyncLoader()
const applied = ref(defaults())
const query = computed<ResultQuery>(() => {
  const f = applied.value
  return {
    ...scope.value,
    page: page.value,
    size: size.value,
    dateFrom: f.range[0],
    dateTo: f.range[1],
    reasonCode: f.reasonCode || undefined,
    sourceNodeId: f.sourceNodeId || undefined,
    taskId: f.taskId || undefined,
    runMode: f.runMode || undefined,
    annotatedState: f.annotatedState || undefined,
    eventId: f.eventId.trim() || undefined,
  }
})

function load() {
  rows.value = []
  total.value = 0
  return run(
    () => searchResults(query.value),
    (result) => {
      const last = Math.max(1, Math.ceil(result.total / result.size))
      if (page.value > last) {
        page.value = last
        void load()
        return
      }
      rows.value = result.items
      total.value = result.total
    },
  )
}
function search() {
  applied.value = { ...filters.value, range: [...filters.value.range] }
  page.value = 1
  total.value = 0
  void load()
}
function selectScope(value: typeof scope.value) {
  scope.value = value
  page.value = 1
  total.value = 0
  void load()
}
function reset() {
  scope.value = allVisible()
  filters.value = defaults()
  treeVersion.value++
  search()
}
watch(
  () => sessionState.epoch,
  () => {
    opened.value = null
    previewImageUrl.value = null
    rows.value = []
    total.value = 0
    if (sessionState.me) reset()
  },
)
onMounted(load)
</script>
<template>
  <section class="content-page results-page">
    <ResultScopeTree :key="treeVersion" :model-value="scope" @update:model-value="selectScope" />
    <div class="results-main">
      <FilterBar :loading="loading" @search="search" @reset="reset">
        <ElFormItem label="发生日期"
          ><ElDatePicker
            v-model="filters.range"
            type="daterange"
            value-format="YYYY-MM-DD"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            :clearable="false"
        /></ElFormItem>
        <ElFormItem label="结果类型"
          ><ResultOptionSelect
            v-model="filters.reasonCode"
            kind="REASON"
            label="类型"
            :range="filters.range"
        /></ElFormItem>
        <ElFormItem label="任务"
          ><ResultOptionSelect
            v-model="filters.taskId"
            kind="TASK"
            label="任务"
            :range="filters.range"
        /></ElFormItem>
        <template v-if="advanced">
          <ElFormItem label="来源节点"
            ><ResultOptionSelect
              v-model="filters.sourceNodeId"
              kind="NODE"
              label="节点"
              :range="filters.range"
          /></ElFormItem>
          <ElFormItem label="运行方式"
            ><ElSelect v-model="filters.runMode" clearable placeholder="全部方式"
              ><ElOption label="正式" value="PRODUCTION" /><ElOption
                label="试运行"
                value="SHADOW" /></ElSelect
          ></ElFormItem>
          <ElFormItem label="图片状态"
            ><ElSelect v-model="filters.annotatedState" clearable placeholder="全部状态"
              ><ElOption
                v-for="(label, value) in evidenceLabels"
                :key="value"
                :value="value"
                :label="label" /></ElSelect
          ></ElFormItem>
          <ElFormItem label="事件 ID"
            ><ElInput v-model="filters.eventId" clearable maxlength="36" placeholder="完整事件 ID"
          /></ElFormItem>
        </template>
        <template #extra-actions
          ><ElButton link type="primary" @click="advanced = !advanced">{{
            advanced ? '收起条件' : '更多条件'
          }}</ElButton></template
        >
      </FilterBar>
      <TablePanel>
        <ResultTable
          :rows="rows"
          :loading="loading"
          empty-text="当前范围内没有识别结果"
          show-details
          @open-image="previewImageUrl = $event.annotatedImageUrl"
          @open-detail="opened = $event.eventId"
        >
          <template v-if="error" #empty>
            <RequestError class="result-error" :error="error" action="加载识别结果" @retry="load" />
          </template>
        </ResultTable>
        <template v-if="!error && !loading" #footer
          ><StandardPagination
            v-model:page="page"
            v-model:size="size"
            :total="total"
            @change="load"
        /></template>
      </TablePanel>
    </div>
    <ResultDetail v-if="opened" :event-id="opened" @close="opened = null" />
    <ElImageViewer
      v-if="previewImageUrl"
      :url-list="[previewImageUrl]"
      teleported
      hide-on-click-modal
      @close="previewImageUrl = null"
    />
  </section>
</template>
<style scoped>
.results-page {
  display: grid;
  grid-template-columns: minmax(210px, 250px) minmax(0, 1fr);
  align-items: start;
  gap: 14px;
}
.result-error {
  display: inline-block;
  padding: 12px 0;
}
.results-main {
  min-width: 0;
  display: grid;
  gap: 12px;
}
.results-main :deep(.el-select) {
  width: 160px;
}
.results-main :deep(.el-date-editor--daterange) {
  max-width: 100%;
  width: 255px;
}
@media (max-width: 860px) {
  .results-page {
    grid-template-columns: minmax(0, 1fr);
  }
  .results-page :deep(.scope-items) {
    max-height: 240px;
  }
}
</style>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton, ElFormItem, ElInput, ElTable, ElTableColumn, vLoading } from 'element-plus'
import FilterBar from '../../../components/ui/FilterBar.vue'
import TablePanel from '../../../components/table/TablePanel.vue'
import TableActions from '../../../components/table/TableActions.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { confirmDanger } from '../../../utils/confirm'
import { deleteCategory, listCategories, type ScenarioCategory } from './api/api'
import CategoryForm from './CategoryForm.vue'
defineOptions({ name: 'AlgorithmCategories' })
const keyword = ref(''),
  query = ref(''),
  rows = ref<ScenarioCategory[]>([]),
  page = ref(1),
  size = ref(20),
  total = ref(0)
const editing = ref<ScenarioCategory | null | undefined>(undefined)
const { loading, error, run } = useAsyncLoader(),
  removal = useAsyncLoader()
function load() {
  return run(
    () => listCategories(query.value, page.value, size.value),
    (result) => {
      rows.value = result.items
      total.value = result.total
      const last = Math.max(1, Math.ceil(total.value / size.value))
      if (page.value > last) {
        page.value = last
        void load()
      }
    },
  )
}
function search() {
  query.value = keyword.value.trim()
  page.value = 1
  void load()
}
function reset() {
  keyword.value = ''
  search()
}
function saved() {
  editing.value = undefined
  void load()
}
async function remove(row: ScenarioCategory) {
  if (removal.loading.value || row.usageCount) return
  const alive = removal.captureScope()
  if (!(await confirmDanger('确定删除分类「' + row.name + '」？', '删除分类')) || !alive()) return
  await removal.run(() => deleteCategory(row), load)
  if (alive() && removal.error.value) void load()
}
onMounted(load)
</script>
<template>
  <div class="content-page">
    <FilterBar :loading="loading" @search="search" @reset="reset">
      <ElFormItem label="分类"
        ><ElInput v-model="keyword" clearable placeholder="名称或编码"
      /></ElFormItem>
    </FilterBar>
    <RequestError :error="error || removal.error.value" />
    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions
        ><ElButton type="primary" @click="editing = null">新增分类</ElButton></template
      >
      <template #tools><ElButton :loading="loading" @click="load">刷新</ElButton></template>
      <ElTable
        v-loading="loading"
        :data="rows"
        row-key="id"
        border
        :empty-text="error ? '分类列表读取失败' : query ? '未找到符合条件的分类' : '暂无分类'"
      >
        <ElTableColumn prop="name" label="分类名称" min-width="150" />
        <ElTableColumn prop="code" label="分类编码" min-width="145" />
        <ElTableColumn prop="usageCount" label="引用场景数" width="105" />
        <ElTableColumn label="操作" width="135">
          <template #default="{ row }">
            <TableActions compact
              ><ElButton link type="primary" @click="editing = row as ScenarioCategory"
                >编辑</ElButton
              >
              <ElButton
                link
                type="danger"
                :disabled="row.usageCount > 0 || removal.loading.value"
                :title="row.usageCount ? '分类仍有场景引用（含历史保留的场景）' : undefined"
                @click="remove(row as ScenarioCategory)"
                >删除</ElButton
              ></TableActions
            >
          </template>
        </ElTableColumn>
      </ElTable>
      <template #footer
        ><StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load"
      /></template>
    </TablePanel>
    <CategoryForm
      v-if="editing !== undefined"
      :category="editing"
      @close="editing = undefined"
      @saved="saved"
    />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  ElButton,
  ElEmpty,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import FilterBar from '../../../components/ui/FilterBar.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import TablePanel from '../../../components/table/TablePanel.vue'
import TableActions from '../../../components/table/TableActions.vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { confirmDanger } from '../../../utils/confirm'
import { formatDateTime } from '../../../utils/dateTime'
import type { Scene } from './types'
import CategorySelect from '../categories/CategorySelect.vue'
import { listScenes, deleteScene, toggleScene } from './api'
import SceneForm from './SceneForm.vue'
defineOptions({ name: 'AlgorithmScenarios' })
const keyword = ref(''),
  category = ref(''),
  enabled = ref<'' | 'true' | 'false'>(''),
  page = ref(1),
  size = ref(20),
  total = ref(0),
  rows = ref<Scene[]>([])
const filter = ref<{ keyword?: string; category?: string; enabled?: boolean }>({})
const { run, loading, error, captureScope } = useAsyncLoader()
const mutation = ref<unknown>(null),
  busy = ref(false)
const form = ref<Scene | null | undefined>(undefined)
async function load() {
  await run(
    () => listScenes({ ...filter.value, page: page.value, size: size.value }),
    (result) => {
      rows.value = result.items
      total.value = result.total
      if (!rows.value.length && page.value > 1 && (page.value - 1) * size.value >= total.value) {
        page.value = Math.max(1, Math.ceil(total.value / size.value))
        void load()
      }
    },
  )
}
function search() {
  page.value = 1
  filter.value = {
    keyword: keyword.value.trim() || undefined,
    category: category.value || undefined,
    enabled: enabled.value === 'true' ? true : enabled.value === 'false' ? false : undefined,
  }
  void load()
}
function reset() {
  keyword.value = ''
  category.value = ''
  enabled.value = ''
  search()
}
function saved() {
  form.value = undefined
  void load()
}
async function change(scene: Scene, remove: boolean) {
  if (busy.value) return
  const action = remove ? '删除' : scene.enabled ? '停用' : '启用'
  const message = remove
    ? '删除后无法恢复。'
    : scene.enabled
      ? '停用后，此场景将从启用列表中移除。'
      : '将此场景恢复为启用状态？'
  const alive = captureScope()
  busy.value = true
  mutation.value = null
  try {
    if (!(await confirmDanger(message, action + '场景「' + scene.name + '」', action)) || !alive())
      return
    if (remove) await deleteScene(scene)
    else await toggleScene(scene)
    if (alive()) await load()
  } catch (e) {
    if (alive()) mutation.value = e
  } finally {
    busy.value = false
  }
}
onMounted(load)
</script>
<template>
  <div class="content-page">
    <FilterBar :loading="loading" @search="search" @reset="reset">
      <ElFormItem label="场景"
        ><ElInput v-model="keyword" clearable placeholder="名称或编码"
      /></ElFormItem>
      <ElFormItem label="分类"
        ><CategorySelect
          v-model="category"
          clearable
          placeholder="全部分类"
          empty-text="暂无分类"
          style="width: 155px"
        />
      </ElFormItem>
      <ElFormItem label="状态"
        ><ElSelect v-model="enabled" clearable placeholder="全部状态" style="width: 120px"
          ><ElOption label="启用" value="true" /><ElOption label="停用" value="false" /></ElSelect
      ></ElFormItem> </FilterBar
    ><RequestError :error="error || mutation" />
    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions
        ><ElButton type="primary" @click="form = null">新增场景</ElButton></template
      >
      <template #tools><ElButton :loading="loading" @click="load">刷新</ElButton></template>
      <ElTable v-loading="loading" :data="rows" row-key="id" border>
        <template #empty
          ><ElEmpty
            :image-size="64"
            :description="
              error
                ? '场景列表读取失败'
                : Object.values(filter).some((v) => v !== undefined)
                  ? '未找到符合条件的场景'
                  : '暂无场景'
            "
            ><ElButton v-if="error" @click="load">重新加载</ElButton
            ><ElButton v-else-if="Object.values(filter).some((v) => v !== undefined)" @click="reset"
              >清除筛选</ElButton
            ><ElButton v-else @click="form = null">新增场景</ElButton></ElEmpty
          ></template
        >
        <ElTableColumn prop="name" label="场景名称" min-width="150" />
        <ElTableColumn prop="scenarioCode" label="场景编码" min-width="150" />
        <ElTableColumn prop="categoryName" label="分类" min-width="110" />
        <ElTableColumn label="状态" width="85"
          ><template #default="{ row }"
            ><ElTag :type="row.enabled ? 'success' : 'info'" effect="plain">{{
              row.enabled ? '启用' : '停用'
            }}</ElTag></template
          ></ElTableColumn
        >
        <ElTableColumn label="更新时间" min-width="155"
          ><template #default="{ row }">{{
            formatDateTime(row.updatedAt)
          }}</template></ElTableColumn
        >
        <ElTableColumn label="操作" min-width="190"
          ><template #default="{ row }"
            ><TableActions compact
              ><ElButton link type="primary" @click="form = row as Scene">编辑</ElButton
              ><ElButton link :disabled="busy" @click="change(row as Scene, false)">{{
                row.enabled ? '停用' : '启用'
              }}</ElButton
              ><ElButton link type="danger" :disabled="busy" @click="change(row as Scene, true)"
                >删除</ElButton
              ></TableActions
            ></template
          ></ElTableColumn
        >
      </ElTable>
      <template #footer
        ><StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load"
      /></template>
    </TablePanel>
    <SceneForm v-if="form !== undefined" :scene="form" @close="form = undefined" @saved="saved" />
  </div>
</template>

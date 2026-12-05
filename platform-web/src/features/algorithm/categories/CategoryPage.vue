<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  ElButton,
  ElEmpty,
  ElFormItem,
  ElInput,
  ElTable,
  ElTableColumn,
  ElTag,
  ElTooltip,
  vLoading,
} from 'element-plus'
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

const keyword = ref('')
const query = ref('')
const rows = ref<ScenarioCategory[]>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const editing = ref<ScenarioCategory | null | undefined>(undefined)

const { loading, error, run } = useAsyncLoader()
const removal = useAsyncLoader()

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
      <ElFormItem label="分类">
        <ElInput v-model="keyword" clearable placeholder="名称或编码" />
      </ElFormItem>
    </FilterBar>

    <RequestError :error="error || removal.error.value" />

    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions>
        <ElButton type="primary" @click="editing = null">新增分类</ElButton>
        <span v-if="total > 0" class="sf-count-pill">共 {{ total }} 个分类</span>
      </template>
      <template #tools>
        <ElButton :loading="loading" @click="load">刷新</ElButton>
      </template>

      <ElTable v-loading="loading" :data="rows" row-key="id" border>
        <template #empty>
          <ElEmpty
            :image-size="64"
            :description="error ? '分类列表读取失败' : query ? '未找到符合条件的分类' : '暂无分类'"
          >
            <ElButton v-if="error" @click="load">重新加载</ElButton>
            <ElButton v-else-if="query" @click="reset">清除筛选</ElButton>
            <ElButton v-else type="primary" @click="editing = null">新增分类</ElButton>
          </ElEmpty>
        </template>

        <ElTableColumn prop="name" label="分类名称" min-width="160" show-overflow-tooltip />
        <ElTableColumn label="分类编码" min-width="155" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="sf-mono">{{ row.code }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn label="引用场景数" width="120" align="center">
          <template #default="{ row }">
            <ElTag :type="row.usageCount > 0 ? 'primary' : 'info'" size="small" effect="plain">
              {{ row.usageCount }} 个
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="操作"
          width="136"
          fixed="right"
          class-name="table-actions-column"
          :resizable="false"
        >
          <template #default="{ row }">
            <TableActions compact>
              <ElButton link type="primary" @click="editing = row as ScenarioCategory"
                >编辑</ElButton
              >
              <ElTooltip
                v-if="row.usageCount > 0"
                content="该分类仍有场景引用（含历史保留的场景），暂不可删除"
                placement="top"
              >
                <span class="disabled-delete-wrap">
                  <ElButton link type="danger" disabled>删除</ElButton>
                </span>
              </ElTooltip>
              <ElButton
                v-else
                link
                type="danger"
                :disabled="removal.loading.value"
                @click="remove(row as ScenarioCategory)"
              >
                删除
              </ElButton>
            </TableActions>
          </template>
        </ElTableColumn>
      </ElTable>

      <template #footer>
        <StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load" />
      </template>
    </TablePanel>

    <CategoryForm
      v-if="editing !== undefined"
      :category="editing"
      @close="editing = undefined"
      @saved="saved"
    />
  </div>
</template>

<style scoped>
.disabled-delete-wrap {
  display: inline-flex;
  align-items: center;
}
</style>

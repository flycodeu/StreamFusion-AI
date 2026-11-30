<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton, ElFormItem, ElInput, ElTable, ElTableColumn, vLoading } from 'element-plus'
import * as api from '../../api/departments/api'
import type { Department } from '../../api/departments/types'
import RequestError from '../../components/feedback/RequestError.vue'
import ColumnPicker from '../../components/table/ColumnPicker.vue'
import TableActions from '../../components/table/TableActions.vue'
import TablePanel from '../../components/table/TablePanel.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import { useColumns } from '../../composables/table/useColumns'
import { useTableSelection } from '../../composables/table/useTableSelection'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import DepartmentEditorDialog from '../../features/department/DepartmentEditorDialog.vue'
import { confirmDanger } from '../../utils/confirm'
import { flattenTree } from '../../utils/tree'

defineOptions({ name: 'SystemDepartment' })

const columns = useColumns('departments', ['name', 'memberCount', 'sortOrder'])
const rows = ref<Department[]>([])
const allRows = ref<Department[]>([])
const name = ref('')
const deleting = ref(false)
const { loading, error, captureScope, run: runLoad } = useAsyncLoader()
const editorRef = ref<InstanceType<typeof DepartmentEditorDialog> | null>(null)
const completeNodes = computed(
  () => new Map(flattenTree(allRows.value).map((node) => [node.id, node])),
)
const asDepartment = (row: unknown): Department => row as Department
const { singleSelected, setSelection, clearSelection } = useTableSelection<Department>()

async function load(): Promise<void> {
  await runLoad(
    async () => {
      const keyword = name.value.trim()
      return keyword
        ? Promise.all([api.getDepartments(keyword), api.getDepartments()])
        : api.getDepartments().then((result) => [result, result] as const)
    },
    ([filtered, all]) => {
      rows.value = filtered
      allRows.value = all
      clearSelection()
    },
  )
}

function resetSearch(): void {
  name.value = ''
  void load()
}

function openCreate(parent: Department | null = null): void {
  error.value = null
  editorRef.value?.openCreate(parent)
}

function openEdit(node: Department): void {
  error.value = null
  editorRef.value?.openEdit(completeNodes.value.get(node.id) || node)
}

function editSelected(): void {
  if (singleSelected.value) openEdit(singleSelected.value)
}

async function remove(node: Department): Promise<void> {
  if (deleting.value) return
  const inScope = captureScope()
  deleting.value = true
  try {
    if (!(await confirmDanger(`删除部门“${node.name}”？`, '确认删除')) || !inScope()) return
    await api.deleteDepartment(node)
    if (!inScope()) return
    await load()
  } catch (cause) {
    if (inScope()) error.value = cause
  } finally {
    deleting.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="content-page">
    <FilterBar :loading="loading" @search="load" @reset="resetSearch">
      <ElFormItem label="部门名称">
        <ElInput v-model="name" class="search-field" placeholder="请输入部门名称" clearable />
      </ElFormItem>
    </FilterBar>
    <RequestError :error="error" />
    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions>
        <ElButton type="primary" @click="openCreate()">新建部门</ElButton>
        <ElButton :disabled="!singleSelected || loading" @click="editSelected">编辑</ElButton>
      </template>
      <template #tools>
        <ElButton :loading="loading" @click="load">刷新</ElButton>
        <ColumnPicker
          v-model="columns"
          :options="[
            { key: 'name', label: '部门名称' },
            { key: 'memberCount', label: '直属人数' },
            { key: 'sortOrder', label: '排序' },
          ]"
        />
      </template>
      <ElTable
        v-loading="loading"
        border
        :data="rows"
        row-key="id"
        :tree-props="{ children: 'children', checkStrictly: true }"
        style="width: 100%"
        empty-text="暂无部门"
        default-expand-all
        @selection-change="setSelection"
      >
        <ElTableColumn type="selection" width="48" align="center" />
        <ElTableColumn
          v-if="columns.includes('name')"
          prop="name"
          label="部门名称"
          min-width="260"
        />
        <ElTableColumn
          v-if="columns.includes('memberCount')"
          prop="memberCount"
          label="直属人数"
          min-width="160"
        />
        <ElTableColumn
          v-if="columns.includes('sortOrder')"
          prop="sortOrder"
          label="排序"
          min-width="120"
        />
        <ElTableColumn
          label="操作"
          min-width="190"
          fixed="right"
          class-name="table-actions-column"
          :resizable="false"
          ><template #default="{ row }"
            ><TableActions compact>
              <ElButton link type="primary" @click="openEdit(asDepartment(row))">编辑</ElButton>
              <ElButton link type="primary" @click="openCreate(asDepartment(row))"
                >新增下级</ElButton
              ><ElButton
                link
                class="table-action-end"
                type="danger"
                :disabled="
                  deleting ||
                  (completeNodes.get(row.id)?.children.length ?? row.children.length) > 0 ||
                  row.memberCount > 0
                "
                @click="remove(asDepartment(row))"
                >删除</ElButton
              >
            </TableActions></template
          ></ElTableColumn
        >
      </ElTable>
    </TablePanel>
    <DepartmentEditorDialog ref="editorRef" :all-rows="allRows" @saved="load" />
  </div>
</template>

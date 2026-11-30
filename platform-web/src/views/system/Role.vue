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
import * as api from '../../api/roles/api'
import type { Role } from '../../api/roles/types'
import RequestError from '../../components/feedback/RequestError.vue'
import ColumnPicker from '../../components/table/ColumnPicker.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import TableActions from '../../components/table/TableActions.vue'
import TablePanel from '../../components/table/TablePanel.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import { useColumns } from '../../composables/table/useColumns'
import { useTableSelection } from '../../composables/table/useTableSelection'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import RoleEditorDialog from '../../features/role/RoleEditorDialog.vue'
import RoleMenuDialog from '../../features/role/RoleMenuDialog.vue'
import { confirmDanger } from '../../utils/confirm'

defineOptions({ name: 'SystemRole' })

const columns = useColumns('roles', ['code', 'name', 'description', 'status'])
const rows = ref<Role[]>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const keyword = ref('')
const status = ref('')
const deleting = ref(false)
const statusChanging = ref<string[]>([])
const { loading, error, captureScope, revision, run: runLoad } = useAsyncLoader()
const asRole = (row: unknown): Role => row as Role
const editorRef = ref<InstanceType<typeof RoleEditorDialog> | null>(null)
const menuDialogRef = ref<InstanceType<typeof RoleMenuDialog> | null>(null)
const { singleSelected, setSelection, clearSelection } = useTableSelection<Role>()

async function load(): Promise<void> {
  await runLoad(
    () =>
      api.getRoles({
        page: page.value,
        size: size.value,
        keyword: keyword.value.trim() || undefined,
        status: status.value || undefined,
      }),
    (result) => {
      rows.value = result.items
      clearSelection()
      total.value = result.total
    },
  )
}

function search(): void {
  page.value = 1
  void load()
}

function resetSearch(): void {
  keyword.value = ''
  status.value = ''
  search()
}

function openCreate(): void {
  error.value = null
  editorRef.value?.openCreate()
}

function openEdit(role: Role): void {
  error.value = null
  editorRef.value?.openEdit(role)
}

function editSelected(): void {
  if (singleSelected.value && singleSelected.value.code !== 'SUPER_ADMIN')
    openEdit(singleSelected.value)
}

function openMenus(role: Role): Promise<void> {
  return menuDialogRef.value!.openMenus(role)
}

async function changeStatus(role: Role): Promise<void> {
  if (role.code === 'SUPER_ADMIN' || statusChanging.value.includes(role.id)) return
  const inScope = captureScope()
  const current = revision()
  statusChanging.value.push(role.id)
  error.value = null
  try {
    const updated = await api.changeRoleStatus(role, role.status !== 'ENABLED')
    if (!inScope()) return
    if (
      current === revision() &&
      status.value &&
      status.value !== updated.status &&
      rows.value.length === 1 &&
      rows.value[0]?.id === role.id &&
      page.value > 1
    )
      page.value--
    await load()
  } catch (cause) {
    if (inScope()) error.value = cause
  } finally {
    statusChanging.value = statusChanging.value.filter((id) => id !== role.id)
  }
}

async function remove(role: Role): Promise<void> {
  if (deleting.value) return
  const inScope = captureScope()
  const current = revision()
  deleting.value = true
  try {
    if (!(await confirmDanger(`删除角色“${role.name}”？`, '确认删除')) || !inScope()) return
    await api.deleteRole(role)
    if (!inScope()) return
    if (
      current === revision() &&
      rows.value.length === 1 &&
      rows.value[0]?.id === role.id &&
      page.value > 1
    )
      page.value--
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
    <FilterBar :loading="loading" @search="search" @reset="resetSearch">
      <ElFormItem label="角色">
        <ElInput v-model="keyword" class="search-field" placeholder="请输入编码或名称" clearable />
      </ElFormItem>
      <ElFormItem label="状态">
        <ElSelect v-model="status" class="status-field" placeholder="全部状态" clearable>
          <ElOption label="启用" value="ENABLED" />
          <ElOption label="停用" value="DISABLED" />
        </ElSelect>
      </ElFormItem>
    </FilterBar>
    <RequestError :error="error" />
    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions>
        <ElButton type="primary" @click="openCreate">新建角色</ElButton>
        <ElButton
          :disabled="!singleSelected || singleSelected.code === 'SUPER_ADMIN' || loading"
          @click="editSelected"
          >编辑</ElButton
        >
      </template>
      <template #tools>
        <ElButton :loading="loading" @click="load">刷新</ElButton>
        <ColumnPicker
          v-model="columns"
          :options="[
            { key: 'code', label: '编码' },
            { key: 'name', label: '名称' },
            { key: 'description', label: '说明' },
            { key: 'status', label: '状态' },
          ]"
        />
      </template>
      <ElTable
        v-loading="loading"
        border
        :data="rows"
        row-key="id"
        style="width: 100%"
        empty-text="暂无角色"
        @selection-change="setSelection"
      >
        <template #empty>
          <ElEmpty
            :image-size="64"
            :description="
              error ? '角色列表读取失败' : keyword || status ? '未找到符合条件的角色' : '暂无角色'
            "
          >
            <ElButton v-if="error" @click="load">重新加载</ElButton>
            <ElButton v-else-if="keyword || status" @click="resetSearch">重置筛选</ElButton>
            <ElButton v-else type="primary" @click="openCreate">新建角色</ElButton>
          </ElEmpty>
        </template>
        <ElTableColumn type="selection" width="48" align="center" />
        <ElTableColumn v-if="columns.includes('code')" prop="code" label="编码" min-width="150" />
        <ElTableColumn v-if="columns.includes('name')" prop="name" label="名称" min-width="150" />
        <ElTableColumn
          v-if="columns.includes('description')"
          prop="description"
          label="说明"
          min-width="170"
          show-overflow-tooltip
        />
        <ElTableColumn v-if="columns.includes('status')" label="状态" width="100"
          ><template #default="{ row }"
            ><ElTag :type="row.status === 'ENABLED' ? 'success' : 'info'" effect="plain">{{
              row.status === 'ENABLED' ? '启用' : '停用'
            }}</ElTag></template
          ></ElTableColumn
        >
        <ElTableColumn
          label="操作"
          min-width="240"
          fixed="right"
          class-name="table-actions-column"
          :resizable="false"
          ><template #default="{ row }"
            ><TableActions compact>
              <ElButton
                link
                type="primary"
                :disabled="row.code === 'SUPER_ADMIN'"
                @click="openEdit(asRole(row))"
                >编辑</ElButton
              >
              <ElButton
                link
                type="primary"
                :disabled="row.code === 'SUPER_ADMIN'"
                @click="openMenus(asRole(row))"
                >配置页面</ElButton
              >
              <ElButton
                link
                type="primary"
                :disabled="row.code === 'SUPER_ADMIN'"
                :loading="statusChanging.includes(row.id)"
                @click="changeStatus(asRole(row))"
                >{{ row.status === 'ENABLED' ? '停用' : '启用' }}</ElButton
              >
              <ElButton
                link
                type="danger"
                :disabled="row.code === 'SUPER_ADMIN' || deleting"
                @click="remove(asRole(row))"
                >删除</ElButton
              >
            </TableActions></template
          ></ElTableColumn
        >
      </ElTable>
      <template #footer>
        <StandardPagination v-model:page="page" v-model:size="size" :total="total" @change="load" />
      </template>
    </TablePanel>
    <RoleEditorDialog ref="editorRef" @saved="load" />
    <RoleMenuDialog ref="menuDialogRef" @saved="load" @load-error="error = $event" />
  </div>
</template>

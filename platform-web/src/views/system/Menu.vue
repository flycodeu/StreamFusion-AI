<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ElButton,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
  ElTable,
  ElTableColumn,
  ElTag,
  vLoading,
} from 'element-plus'
import * as api from '../../api/menus/api'
import type { MenuNode } from '../../api/menus/types'
import RequestError from '../../components/feedback/RequestError.vue'
import ColumnPicker from '../../components/table/ColumnPicker.vue'
import TableActions from '../../components/table/TableActions.vue'
import TablePanel from '../../components/table/TablePanel.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import { useColumns } from '../../composables/table/useColumns'
import { useTableSelection } from '../../composables/table/useTableSelection'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import MenuEditorDialog from '../../features/menu/MenuEditorDialog.vue'
import { menuTypeLabel, menuTypeLabels } from '../../features/menu/presentation'
import { refreshIdentity } from '../../session/session'
import { confirmDanger } from '../../utils/confirm'

defineOptions({ name: 'SystemMenu' })

const router = useRouter()
const route = useRoute()
const columns = useColumns('menus', [
  'name',
  'type',
  'key',
  'path',
  'enabled',
  'visible',
  'sortOrder',
])
const { singleSelected, setSelection, clearSelection } = useTableSelection<MenuNode>()
const rows = ref<MenuNode[]>([])
const tableRevision = ref(0)
const appliedQuery = ref<Parameters<typeof api.getMenus>[0]>({})
const name = ref('')
const type = ref('')
const enabled = ref<boolean | null>(null)
const deleting = ref(false)
const editorLoading = ref(false)
const { loading, error, captureScope, revision, run: runLoad } = useAsyncLoader()
const editorRef = ref<InstanceType<typeof MenuEditorDialog> | null>(null)
const asMenu = (row: unknown): MenuNode => row as MenuNode
let failedChild: { id: string; cause: unknown } | null = null

function query() {
  return {
    name: name.value.trim() || undefined,
    type: type.value || undefined,
    enabled: typeof enabled.value === 'boolean' ? enabled.value : undefined,
  }
}

async function load(): Promise<void> {
  failedChild = null
  clearSelection()
  const requested = query()
  await runLoad(
    () => api.getMenus({ ...requested, lazy: true }),
    (result) => {
      rows.value = result
      appliedQuery.value = requested
      tableRevision.value++
    },
  )
}

async function loadChildren(
  row: MenuNode,
  treeNode: { loading?: boolean },
  resolve: (data: MenuNode[]) => void,
): Promise<void> {
  const current = revision()
  const inScope = captureScope()
  try {
    const children = await api.getMenus({ ...appliedQuery.value, lazy: true, parentId: row.id })
    if (current === revision() && inScope()) {
      resolve(children)
      if (failedChild?.id === row.id && error.value === failedChild.cause) {
        error.value = null
        failedChild = null
      }
    }
  } catch (cause) {
    if (current === revision() && inScope()) {
      failedChild = { id: row.id, cause }
      error.value = cause
    }
    // Keep this node retryable; resolving [] would permanently cache a failed load as empty.
  } finally {
    treeNode.loading = false
  }
}

function reset(): void {
  name.value = ''
  type.value = ''
  enabled.value = null
  void load()
}

const blank = (parent: MenuNode | null = null): Promise<void> =>
  editorRef.value!.openEditor(null, parent)
const openEdit = (node: MenuNode): Promise<void> => editorRef.value!.openEditor(node)

async function refreshNavigation(): Promise<void> {
  await refreshIdentity()
  // Re-enter the guard so a renamed, disabled or removed current menu cannot remain mounted.
  await router.replace({ path: route.path, query: route.query, hash: route.hash, force: true })
}

async function onSaved(): Promise<void> {
  const inScope = captureScope()
  await load()
  if (inScope()) await refreshNavigation()
}

async function remove(node: MenuNode): Promise<void> {
  if (deleting.value) return
  const inScope = captureScope()
  deleting.value = true
  try {
    if (!(await confirmDanger(`删除菜单“${node.name}”？`, '确认删除')) || !inScope()) return
    await api.deleteMenu(node)
    if (!inScope()) return
    await load()
    if (inScope()) await refreshNavigation()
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
    <FilterBar :loading="loading" @search="load" @reset="reset">
      <ElFormItem label="菜单名称"
        ><ElInput v-model="name" class="search-field" placeholder="请输入菜单名称" clearable
      /></ElFormItem>
      <ElFormItem label="菜单类型"
        ><ElSelect v-model="type" class="status-field" placeholder="全部" clearable
          ><ElOption
            v-for="(label, value) in menuTypeLabels"
            :key="value"
            :label="label"
            :value="value" /></ElSelect
      ></ElFormItem>
      <ElFormItem label="状态"
        ><ElSelect v-model="enabled" class="status-field" placeholder="全部" clearable
          ><ElOption label="启用" :value="true" /><ElOption label="停用" :value="false" /></ElSelect
      ></ElFormItem>
    </FilterBar>
    <RequestError :error="error" />
    <TablePanel :initial-loading="loading && !rows.length">
      <template #actions
        ><ElButton type="primary" :disabled="editorLoading" @click="blank()">新建菜单</ElButton
        ><ElButton
          :disabled="!singleSelected || editorLoading"
          @click="singleSelected && openEdit(singleSelected)"
          >编辑</ElButton
        ></template
      >
      <template #tools
        ><ElButton :loading="loading" @click="load">刷新</ElButton
        ><ColumnPicker
          v-model="columns"
          :options="[
            { key: 'name', label: '菜单名称' },
            { key: 'type', label: '类型' },
            { key: 'key', label: '唯一标识' },
            { key: 'path', label: '页面路径' },
            { key: 'enabled', label: '状态' },
            { key: 'visible', label: '导航显示' },
            { key: 'sortOrder', label: '排序' },
          ]"
      /></template>
      <ElTable
        v-loading="loading"
        border
        :key="tableRevision"
        :data="rows"
        row-key="id"
        :lazy="true"
        :load="loadChildren"
        :tree-props="{ children: 'children', hasChildren: 'hasChildren', checkStrictly: true }"
        style="width: 100%"
        empty-text="暂无菜单"
        @selection-change="setSelection"
      >
        <ElTableColumn type="selection" width="48" align="center" />
        <ElTableColumn
          v-if="columns.includes('name')"
          prop="name"
          label="菜单名称"
          min-width="190"
          show-overflow-tooltip
        />
        <ElTableColumn v-if="columns.includes('type')" label="类型" width="80"
          ><template #default="{ row }">{{ menuTypeLabel(row.type) }}</template></ElTableColumn
        >
        <ElTableColumn
          v-if="columns.includes('key')"
          label="唯一标识"
          min-width="130"
          show-overflow-tooltip
          ><template #default="{ row }">{{ row.page?.routeName || '—' }}</template></ElTableColumn
        >
        <ElTableColumn
          v-if="columns.includes('path')"
          label="页面路径"
          min-width="180"
          show-overflow-tooltip
          ><template #default="{ row }">{{ row.page?.path || '—' }}</template></ElTableColumn
        >
        <ElTableColumn v-if="columns.includes('enabled')" label="状态" width="90"
          ><template #default="{ row }"
            ><ElTag :type="row.enabled ? 'success' : 'info'" effect="plain">{{
              row.enabled ? '启用' : '停用'
            }}</ElTag></template
          ></ElTableColumn
        >
        <ElTableColumn v-if="columns.includes('visible')" label="导航显示" width="90"
          ><template #default="{ row }">{{
            row.visible ? '显示' : '隐藏'
          }}</template></ElTableColumn
        >
        <ElTableColumn
          v-if="columns.includes('sortOrder')"
          prop="sortOrder"
          label="排序"
          width="70"
        />
        <ElTableColumn
          label="操作"
          min-width="190"
          fixed="right"
          class-name="table-actions-column"
          :resizable="false"
          ><template #default="{ row }"
            ><TableActions compact>
              <ElButton link type="primary" :disabled="editorLoading" @click="openEdit(asMenu(row))"
                >编辑</ElButton
              >
              <ElButton
                v-if="row.type === 'DIRECTORY'"
                link
                type="primary"
                @click="blank(asMenu(row))"
                >新增下级</ElButton
              ><ElButton
                link
                class="table-action-end"
                type="danger"
                :disabled="deleting || row.hasChildren || row.children.length > 0"
                @click="remove(asMenu(row))"
                >删除</ElButton
              >
            </TableActions></template
          ></ElTableColumn
        >
      </ElTable>
    </TablePanel>
    <MenuEditorDialog
      ref="editorRef"
      v-model:loading="editorLoading"
      @saved="onSaved"
      @load-error="error = $event"
    />
  </div>
</template>

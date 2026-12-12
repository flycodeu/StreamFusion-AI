<script setup lang="ts">
/** 相机管理工作台主页面：协调左侧分组树、设备分页表格、批量删除、详单抽屉及接入向导。 */
import { computed, defineAsyncComponent, onMounted, ref, watch } from 'vue'
import type { AsyncComponentLoader, Component } from 'vue'
import { useRouter } from 'vue-router'
import { sessionState } from '../../../session/state'
import { findPreviewPath } from '../../../router/menuPath'
import { useDeviceRefresh } from '../status/runs/useDeviceRefresh'
import {
  ElButton,
  ElCheckbox,
  ElEmpty,
  ElFormItem,
  ElInput,
  ElMessage,
  ElOption,
  ElSelect,
} from 'element-plus'
import type { AccessEntry } from '../access/wizard/useAccessWizard'
import * as api from '../device/api/api'
import type { CameraDeviceGroup, CameraDeviceHeader, Lifecycle } from '../device/api/types'
import RequestError from '../../../components/feedback/RequestError.vue'
import TablePanel from '../../../components/table/TablePanel.vue'
import ColumnPicker from '../../../components/table/ColumnPicker.vue'
import StandardPagination from '../../../components/table/StandardPagination.vue'
import FilterBar from '../../../components/ui/FilterBar.vue'
import { useColumns } from '../../../composables/table/useColumns'
import { useTableSelection } from '../../../composables/table/useTableSelection'
import { useAsyncLoader } from '../../../composables/useAsyncLoader'
import { useCameraDevicePage } from '../device/useCameraDevicePage'
import { confirmDanger } from '../../../utils/confirm'
import { lifecycleLabels } from '../model/presentation'
import CameraDeviceTable from '../device/components/CameraDeviceTable.vue'
import MobileDeviceList from '../device/components/MobileDeviceList.vue'
import CameraGroupSidebar from '../groups/CameraGroupSidebar.vue'
import CameraWorkspaceHeader from './CameraWorkspaceHeader.vue'
import CameraAddDialog from '../access/wizard/CameraAddDialog.vue'
import { getGroupTree, deleteGroup } from '../groups/api/api'
import type { CameraGroup } from '../groups/api/types'
import './camera-manage.css'

function asyncDialog<T extends Component>(
  loader: AsyncComponentLoader<T>,
  onFailure: () => void,
): T {
  return defineAsyncComponent({
    loader,
    onError(_error, _retry, fail) {
      onFailure()
      ElMessage.error?.('弹窗加载失败，请刷新页面后重试')
      fail()
    },
  })
}

const PlanDialog = asyncDialog(
  () => import('../status/plans/PlanDialog.vue'),
  () => {
    plansOpen.value = false
  },
)
const ImportTasksDialog = asyncDialog(
  () => import('../access/jobs/ImportTasksDialog.vue'),
  () => {
    importTasksOpen.value = false
  },
)
const DeviceDetailPanel = asyncDialog(
  () => import('../device/DeviceDetailPanel.vue'),
  () => {
    selectedDevice.value = null
  },
)
const GroupEditor = asyncDialog(
  () => import('../groups/GroupEditor.vue'),
  () => {
    groupEditor.value = null
  },
)
const DeviceMoveDialog = asyncDialog(
  () => import('../device/components/DeviceMoveDialog.vue'),
  () => {
    movingDevice.value = null
  },
)
const DeviceEditor = asyncDialog(
  () => import('../device/components/DeviceEditor.vue'),
  () => {
    editingDevice.value = null
  },
)
const DeviceDeleteDialog = asyncDialog(
  () => import('../device/components/DeviceDeleteDialog.vue'),
  () => {
    deleteTargets.value = []
  },
)

defineOptions({ name: 'CameraManage' })
const props = withDefaults(defineProps<{ focusGroups?: boolean }>(), { focusGroups: false })
const router = useRouter()
const previewPath = computed(() => findPreviewPath(sessionState.me?.routes || []))
const page = ref(1),
  size = ref(20),
  name = ref(''),
  lifecycle = ref<Lifecycle | null>(null)
const groupId = ref<string | null>(null),
  includeDescendants = ref(true)
const groups = ref<CameraGroup[]>([])
const treeOpen = ref(false)
const { run: runTree, loading: treeLoading, error: treeError, captureScope } = useAsyncLoader()

const pendingOnly = ref(false),
  movingDevice = ref<CameraDeviceGroup | null>(null)
const groupEditor = ref<{ group: CameraGroup | null; parentId: string | null } | null>(null),
  groupDeleting = ref(false)
const deleteTargets = ref<CameraDeviceGroup[]>([])
const deviceDeleting = computed(() => deleteTargets.value.length > 0)
const listReady = ref(false)
const hasFilters = ref(false)
const { selectedRows, setSelection, clearSelection } = useTableSelection<CameraDeviceGroup>()
const selectedGroup = computed(() => groups.value.find((g) => g.groupId === groupId.value))
const groupPath = computed(() => {
  if (pendingOnly.value) return '待归档'
  const names: string[] = []
  let group = selectedGroup.value
  for (let depth = 0; group && depth < 16; depth++) {
    names.unshift(group.name)
    group = groups.value.find((g) => g.groupId === group?.parentId)
  }
  return names.join(' / ') || '全部相机'
})
const creating = ref<AccessEntry | null>(null),
  importTasksOpen = ref(false)
const selectedDevice = ref<CameraDeviceHeader | null>(null)
const plansOpen = ref(false)
const editingDevice = ref<CameraDeviceGroup | null>(null)
function updateDeviceVendor(deviceId: string | undefined, vendorHint: string | null) {
  if (!deviceId) return
  rows.value = rows.value.map((item) =>
    item.deviceId === deviceId ? { ...item, vendorHint } : item,
  )
  if (selectedDevice.value?.deviceId === deviceId) {
    selectedDevice.value = { ...selectedDevice.value, vendorHint }
  }
  if (editingDevice.value?.deviceId === deviceId) {
    editingDevice.value = { ...editingDevice.value, vendorHint }
  }
}
async function deviceSaved(savedName: string) {
  if (selectedDevice.value?.deviceId === editingDevice.value?.deviceId && selectedDevice.value)
    selectedDevice.value = { ...selectedDevice.value, name: savedName }
  editingDevice.value = null
  await refresh()
}
const columns = useColumns(
  'camera-device-workspace-v4',
  ['name', 'source', 'channels', 'connection'],
  ['name', 'channels', 'source', 'model', 'connection', 'lifecycle'],
)
const { rows, total, canManage, storageReady, loading, error, loadDevices } = useCameraDevicePage(
  query,
  (value) => {
    page.value = value
  },
  (items, requested) => {
    listReady.value = true
    hasFilters.value = Boolean(requested.name || requested.lifecycle || requested.groupId)
    clearSelection()
    const current = selectedDevice.value
    if (current)
      selectedDevice.value = items.find((item) => item.deviceId === current.deviceId) ?? current
  },
)
function query(): api.CameraSearch {
  return {
    page: page.value,
    size: size.value,
    name: name.value.trim() || undefined,
    lifecycle: pendingOnly.value ? 'PENDING_ASSIGNMENT' : lifecycle.value || undefined,
    groupId: groupId.value || undefined,
    includeDescendants: includeDescendants.value,
  }
}
async function load() {
  await loadDevices(false)
}
function resetSearch() {
  name.value = ''
  lifecycle.value = null
  groupId.value = null
  pendingOnly.value = false
  includeDescendants.value = true
  search()
}
function search() {
  page.value = 1
  void load()
}
async function created() {
  creating.value = null
  await refresh()
}
let entryTrigger: globalThis.HTMLElement | null = null
watch(
  creating,
  (next) => {
    if (next || !entryTrigger) return
    if (entryTrigger.isConnected) entryTrigger.focus({ preventScroll: true })
    entryTrigger = null
  },
  { flush: 'post' },
)
function openEntry(entry: AccessEntry) {
  if (
    !creating.value &&
    typeof globalThis.HTMLElement !== 'undefined' &&
    globalThis.document.activeElement instanceof globalThis.HTMLElement
  )
    entryTrigger = globalThis.document.activeElement
  creating.value = entry
}
async function viewImportedDevice(deviceId: string, channelId: string) {
  const active = captureScope()
  await created()
  if (!active()) return
  const row = rows.value.find((item) => item.deviceId === deviceId)
  if (row) {
    selectedDevice.value = row
    return
  }
  try {
    const [device, channel] = await Promise.all([
      api.getCameraDevice(deviceId),
      api.getCamera(channelId),
    ])
    if (!active() || channel.deviceId !== device.deviceId) return
    const sameSource = channel.sourceId === device.sourceId
    selectedDevice.value = {
      deviceId,
      name: device.name,
      manufacturer: device.manufacturer ?? null,
      model: device.model ?? null,
      vendorHint: device.vendorHint,
      sourceType: sameSource ? channel.sourceType : null,
      sourceDisplayName: sameSource ? channel.sourceDisplayName : '',
      connectionCategory: sameSource ? (channel.connectionCategory ?? '') : '',
      accessAddress: sameSource ? channel.accessAddress : null,
    }
  } catch (cause) {
    if (active()) error.value = cause
  }
}
async function previewChannel(cameraId: string) {
  if (!previewPath.value) return
  const active = captureScope()
  try {
    const saved = await api.getCamera(cameraId)
    if (!active()) return
    if (saved.lifecycle !== 'ENABLED') {
      await created()
      if (active()) ElMessage.info('请先启用这路通道，再试播')
      return
    }
    creating.value = null
    void router.push({
      path: previewPath.value,
      query: {
        mode: 'device',
        deviceId: saved.deviceId || undefined,
        channelId: cameraId,
      },
    })
  } catch (cause) {
    if (!active()) return
    await created()
    if (active()) error.value = cause
  }
}
function closeImportTasks() {
  importTasksOpen.value = false
  void refresh()
}
async function loadTree() {
  await runTree(
    () => getGroupTree(),
    (result) => {
      groups.value = result
      if (groupId.value && !result.some((g) => g.groupId === groupId.value)) groupId.value = null
    },
  )
}
async function refresh() {
  resetAutoRefresh()
  const active = captureScope()
  await loadTree()
  if (active()) await loadDevices(true)
}
function selectGroup(id: string | null) {
  groupId.value = id
  pendingOnly.value = false
  treeOpen.value = false
  search()
}
function selectPending() {
  groupId.value = null
  pendingOnly.value = true
  treeOpen.value = false
  search()
}
function openPreview(device: CameraDeviceGroup) {
  if (previewPath.value)
    void router.push({
      path: previewPath.value,
      query: { mode: 'device', deviceId: device.deviceId },
    })
}
const resetAutoRefresh = useDeviceRefresh(async () => {
  if (!loading.value && !plansOpen.value && !deviceDeleting.value && !selectedRows.value.length) {
    await load()
    if (error.value) throw error.value
  }
})
async function groupsChanged() {
  groupEditor.value = null
  await refresh()
}
async function moved() {
  movingDevice.value = null
  selectedDevice.value = null
  await refresh()
}
function groupAction(action: 'create' | 'edit' | 'delete', group: CameraGroup) {
  if (!canManage.value || groupDeleting.value) return
  if (action === 'delete') void removeGroup(group)
  else
    groupEditor.value =
      action === 'create'
        ? { group: null, parentId: group.groupId }
        : { group, parentId: group.parentId }
}
async function removeGroup(group: CameraGroup) {
  if (!group || groupDeleting.value || !canManage.value) return
  const active = captureScope()
  groupDeleting.value = true
  try {
    const confirmed = await confirmDanger(
      `删除分组“${group.name}”？有子组、设备或授权引用时不能删除。`,
      '确认删除分组',
    )
    if (!confirmed || !active()) return
    await deleteGroup(group)
    if (active()) await refresh()
  } catch (cause) {
    if (active()) treeError.value = cause
  } finally {
    if (active()) groupDeleting.value = false
  }
}
function removeDevices(targets: CameraDeviceGroup[]) {
  if (!targets.length || deviceDeleting.value || !canManage.value) return
  error.value = null
  deleteTargets.value = [...targets]
}
async function devicesRemoved(keys: string[]) {
  if (selectedDevice.value && keys.includes(selectedDevice.value.deviceId)) {
    selectedDevice.value = null
  }
  await refresh()
}
onMounted(() => {
  if (
    props.focusGroups &&
    typeof globalThis.innerWidth === 'number' &&
    globalThis.innerWidth <= 1100
  ) {
    treeOpen.value = true
  }
  void refresh()
})
</script>
<template>
  <div class="content-page camera-workspace">
    <CameraGroupSidebar
      v-model:open="treeOpen"
      :groups="groups"
      :group-id="groupId"
      :pending-only="pendingOnly"
      :group-path="groupPath"
      :focus-groups="focusGroups"
      :can-manage="canManage"
      :loading="treeLoading"
      :deleting="groupDeleting"
      :error="treeError"
      @reload="loadTree"
      @select-group="selectGroup"
      @select-pending="selectPending"
      @create-root="groupEditor = { group: null, parentId: null }"
      @action="groupAction"
    />
    <section class="camera-list-pane" aria-label="相机管理">
      <CameraWorkspaceHeader
        :focus-groups="focusGroups"
        :group-path="groupPath"
        :total="listReady ? total : null"
        :can-manage="canManage"
        @create-group="groupEditor = { group: null, parentId: groupId }"
        @open-entry="openEntry"
        @open-import-tasks="importTasksOpen = true"
        @open-plans="plansOpen = true"
      />
      <RequestError
        :error="error"
        action="加载相机列表"
        :advice="rows.length ? '未能更新，以下是上次加载的相机。' : undefined"
        @retry="load"
      />
      <TablePanel
        class="camera-table-panel"
        :initial-loading="!rows.length && (loading || (!listReady && !error))"
      >
        <template #actions>
          <FilterBar
            embedded
            class="camera-search-form"
            :loading="loading"
            @search="search"
            @reset="resetSearch"
          >
            <ElFormItem label="相机"
              ><ElInput
                v-model="name"
                class="search-field"
                placeholder="搜索相机名称 / IP"
                clearable
                maxlength="128"
            /></ElFormItem>
            <ElFormItem v-if="groupId"
              ><ElCheckbox v-model="includeDescendants" @change="search"
                >包含下级</ElCheckbox
              ></ElFormItem
            >
            <ElFormItem label="配置状态"
              ><ElSelect
                v-model="lifecycle"
                class="status-field"
                clearable
                placeholder="全部状态"
                :disabled="pendingOnly"
                ><ElOption
                  v-for="(label, value) in lifecycleLabels"
                  :key="value"
                  :value="value"
                  :label="label" /></ElSelect
            ></ElFormItem>
          </FilterBar>
          <ElButton
            v-if="canManage && selectedRows.length"
            type="danger"
            plain
            :loading="deviceDeleting"
            :disabled="!selectedRows.length || loading || deviceDeleting"
            @click="removeDevices(selectedRows)"
            >批量删除 ({{ selectedRows.length }})</ElButton
          >
        </template>
        <template #tools
          ><ElButton :loading="loading || treeLoading" @click="refresh">刷新</ElButton
          ><span class="desktop-column-picker"
            ><ColumnPicker
              v-model="columns"
              :options="[
                { key: 'name', label: '相机名称' },
                { key: 'source', label: '品牌' },
                { key: 'model', label: '型号' },
                { key: 'channels', label: '通道数量' },
                { key: 'connection', label: '连接状态' },
                { key: 'lifecycle', label: '配置状态' },
              ]" /></span
        ></template>
        <ElEmpty
          v-if="!rows.length && !error"
          :image-size="64"
          :description="hasFilters ? '未找到符合条件的相机' : '暂无可访问相机'"
        >
          <ElButton v-if="hasFilters" @click="resetSearch">清空筛选</ElButton>
        </ElEmpty>
        <CameraDeviceTable
          v-if="rows.length"
          :rows="rows"
          :loading="loading"
          :can-manage="canManage"
          :deleting="deviceDeleting"
          :columns="columns"
          :can-preview="Boolean(previewPath)"
          @selection-change="setSelection"
          @preview="openPreview"
          @detail="selectedDevice = $event"
          @move="movingDevice = $event"
          @edit="editingDevice = $event"
          @remove="removeDevices([$event])"
        />
        <MobileDeviceList
          v-if="rows.length"
          :rows="rows"
          :loading="loading"
          :can-manage="canManage"
          :deleting="deviceDeleting"
          :can-preview="Boolean(previewPath)"
          @preview="openPreview"
          @detail="selectedDevice = $event"
          @move="movingDevice = $event"
          @edit="editingDevice = $event"
          @remove="removeDevices([$event])"
        />
        <template v-if="total > 0" #footer>
          <StandardPagination
            v-model:page="page"
            v-model:size="size"
            :total="total"
            @change="load"
          />
        </template>
      </TablePanel>
    </section>
    <GroupEditor
      v-if="groupEditor"
      :group="groupEditor.group"
      :parent-id="groupEditor.parentId"
      @close="groupEditor = null"
      @saved="groupsChanged"
    />
    <DeviceEditor
      v-if="editingDevice"
      :device="editingDevice"
      @close="editingDevice = null"
      @saved="deviceSaved"
      @vendor-changed="(hint) => updateDeviceVendor(editingDevice?.deviceId, hint)"
    />
    <DeviceMoveDialog
      v-if="movingDevice"
      :device-id="movingDevice.deviceId"
      :name="movingDevice.name"
      @close="movingDevice = null"
      @saved="moved"
    />
    <DeviceDetailPanel
      v-if="selectedDevice"
      :key="selectedDevice.deviceId"
      :device="selectedDevice"
      :can-manage="canManage"
      @close="selectedDevice = null"
      @changed="refresh"
      @vendor-changed="(hint) => updateDeviceVendor(selectedDevice?.deviceId, hint)"
    />
    <PlanDialog v-if="plansOpen" @close="plansOpen = false" @changed="refresh" />
    <ImportTasksDialog v-if="importTasksOpen" @close="closeImportTasks" />
    <DeviceDeleteDialog
      v-if="deleteTargets.length"
      :targets="deleteTargets"
      @close="deleteTargets = []"
      @changed="devicesRemoved"
    />
    <CameraAddDialog
      v-if="creating"
      :initial-method="creating"
      :initial-group-id="groupId"
      :storage-ready="storageReady"
      :can-preview="Boolean(previewPath)"
      @changed="refresh"
      @close="created"
      @saved="created"
      @detail="viewImportedDevice"
      @preview="previewChannel"
    />
  </div>
</template>

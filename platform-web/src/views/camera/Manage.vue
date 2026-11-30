<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { sessionState } from '../../session/state'
import { findPreviewPath } from '../../features/preview/model'
import { useDeviceRefresh } from '../../features/camera-status/useDeviceRefresh'
import PlanDialog from '../../features/camera-status/PlanDialog.vue'
import {
  ElButton,
  ElDropdown,
  ElDropdownMenu,
  ElDropdownItem,
  ElCheckbox,
  ElFormItem,
  ElInput,
  ElMessage,
  ElOption,
  ElSelect,
} from 'element-plus'
import * as api from '../../api/camera/api'
import type { CameraDeviceGroup, Lifecycle } from '../../api/camera/types'
import RequestError from '../../components/feedback/RequestError.vue'
import TablePanel from '../../components/table/TablePanel.vue'
import ColumnPicker from '../../components/table/ColumnPicker.vue'
import StandardPagination from '../../components/table/StandardPagination.vue'
import FilterBar from '../../components/ui/FilterBar.vue'
import { useColumns } from '../../composables/table/useColumns'
import { useTableSelection } from '../../composables/table/useTableSelection'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import { useCameraDevicePage } from '../../features/camera/useCameraDevicePage'
import { confirmDanger } from '../../utils/confirm'
import { lifecycleLabels } from '../../features/camera/form'
import CameraDeviceTable from '../../features/camera/CameraDeviceTable.vue'
import MobileDeviceList from '../../features/camera/MobileDeviceList.vue'
import CreateDialog from '../../features/camera/CreateDialog.vue'
import ManualCreateDialog from '../../features/camera/ManualCreateDialog.vue'
import ScanDialog from '../../features/camera-access/ScanDialog.vue'
import ImportTasksDialog from '../../features/camera-access/ImportTasksDialog.vue'
import DeviceDetailPanel from '../../features/camera/DeviceDetailPanel.vue'
import CameraGroupSidebar from '../../features/camera-groups/CameraGroupSidebar.vue'
import GroupEditor from '../../features/camera-groups/GroupEditor.vue'
import DeviceMoveDialog from '../../features/camera/DeviceMoveDialog.vue'
import DeviceEditor from '../../features/camera/DeviceEditor.vue'
import DeviceDeleteDialog from '../../features/camera/DeviceDeleteDialog.vue'
import { getGroupTree, deleteGroup } from '../../api/camera-groups/api'
import type { CameraGroup } from '../../api/camera-groups/types'
import './camera-manage.css'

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
const hasFilters = computed(() =>
  Boolean(name.value || lifecycle.value || groupId.value || pendingOnly.value),
)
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
const creating = ref<'manual' | 'scan' | 'platform' | 'rtsp' | null>(null),
  importTasksOpen = ref(false)
const selectedDevice = ref<CameraDeviceGroup | null>(null)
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
  ['name', 'source', 'model', 'connection'],
  ['name', 'channels', 'source', 'model', 'connection', 'lifecycle'],
)
const { rows, total, canManage, storageReady, loading, error, loadDevices } = useCameraDevicePage(
  query,
  (value) => {
    page.value = value
  },
  (items) => {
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
      <div class="workspace-filter-bar">
        <div class="scope-indicator">
          <span class="scope-label">{{ focusGroups ? '分组视图' : '当前视图' }}</span>
          <span class="scope-name" :title="groupPath">{{ groupPath }}</span>
          <span class="sf-count-pill">共 {{ total }} 台</span>
        </div>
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
      </div>
      <RequestError :error="error" />
      <TablePanel class="camera-table-panel" :initial-loading="loading && !rows.length">
        <template #actions
          ><template v-if="canManage"
            ><ElButton
              v-if="focusGroups"
              type="primary"
              plain
              @click="groupEditor = { group: null, parentId: groupId }"
              >新建分组</ElButton
            ><ElDropdown split-button type="primary" trigger="click" @click="creating = 'rtsp'">
              添加 RTSP 相机
              <template #dropdown
                ><ElDropdownMenu>
                  <ElDropdownItem @click="creating = 'rtsp'">填写 RTSP 地址</ElDropdownItem>
                  <ElDropdownItem @click="creating = 'scan'">搜索设备</ElDropdownItem>
                  <ElDropdownItem @click="creating = 'platform'">从平台导入</ElDropdownItem>
                  <ElDropdownItem @click="creating = 'manual'">仅登记设备档案</ElDropdownItem>
                </ElDropdownMenu></template
              > </ElDropdown
            ><ElButton @click="importTasksOpen = true">导入任务</ElButton
            ><ElButton
              type="danger"
              plain
              :loading="deviceDeleting"
              :disabled="!selectedRows.length || loading || deviceDeleting"
              @click="removeDevices(selectedRows)"
              >{{
                selectedRows.length ? `批量删除 (${selectedRows.length})` : '批量删除'
              }}</ElButton
            ></template
          ></template
        >
        <template #tools
          ><ElButton @click="plansOpen = true">巡检计划</ElButton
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
        <CameraDeviceTable
          :rows="rows"
          :loading="loading"
          :error="error"
          :has-filters="hasFilters"
          :can-manage="canManage"
          :deleting="deviceDeleting"
          :columns="columns"
          :can-preview="Boolean(previewPath)"
          @selection-change="setSelection"
          @reload="load"
          @reset="resetSearch"
          @create-rtsp="creating = 'rtsp'"
          @preview="openPreview"
          @detail="selectedDevice = $event"
          @move="movingDevice = $event"
          @edit="editingDevice = $event"
          @remove="removeDevices([$event])"
        />
        <MobileDeviceList
          :rows="rows"
          :loading="loading"
          :can-manage="canManage"
          :can-preview="Boolean(previewPath)"
          @preview="openPreview"
          @detail="selectedDevice = $event"
          @move="movingDevice = $event"
          @edit="editingDevice = $event"
          @remove="removeDevices([$event])"
        />
        <template #footer>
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
    <ManualCreateDialog
      v-if="creating === 'manual'"
      :storage-ready="storageReady"
      :initial-group-id="groupId"
      @close="creating = null"
      @saved="created"
      @rtsp="creating = 'rtsp'"
    />
    <ScanDialog
      v-else-if="creating === 'scan'"
      :storage-ready="storageReady"
      @close="creating = null"
      @saved="created"
    />
    <CreateDialog
      v-else-if="creating === 'platform' || creating === 'rtsp'"
      :mode="creating"
      :initial-group-id="groupId"
      :can-preview="Boolean(previewPath)"
      @close="creating = null"
      @saved="created"
      @preview="previewChannel"
    />
  </div>
</template>

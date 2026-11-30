<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { ElButton, ElCheckbox, ElInput, ElTree, vLoading } from 'element-plus'
import type { CameraGroup } from '../../api/camera-groups/types'
import { getScopeCameras, getScopeGroupTree } from '../../api/camera-scopes/api'
import type { ScopeCamera } from '../../api/camera-scopes/types'
import RequestError from '../../components/feedback/RequestError.vue'
import { useAsyncLoader } from '../../composables/useAsyncLoader'
import { groupTree } from '../camera-groups/tree'
import {
  buildScopeTreeNodes,
  computeGroupCheckState,
  groupDevicesByGroup,
  indexGroupMaps,
  isGroupCoveredBy,
  mergeDeviceEntries,
  type GroupPageState,
  type ScopeTreeNode,
} from './grantTreeModel'

export type { ScopeTreeNode } from './grantTreeModel'

const props = withDefaults(
  defineProps<{
    disabled: boolean
    allMode?: boolean
    initialCameras?: ScopeCamera[]
  }>(),
  {
    allMode: false,
    initialCameras: () => [],
  },
)
const selectedGroups = defineModel<string[]>({ required: true })
const selectedDevices = defineModel<string[]>('deviceIds', { default: () => [] })

const groups = ref<CameraGroup[]>([])
const deviceMap = ref<Map<string, ScopeCamera>>(new Map())
const groupPages = ref<Record<string, GroupPageState>>({})
const term = ref('')
const expandedKeys = ref<string[]>([])
const tree = ref<InstanceType<typeof ElTree>>()
const { run, loading, error, captureScope, revision } = useAsyncLoader()

const rawGroupTree = computed(() => groupTree(groups.value))
const groupMaps = computed(() => indexGroupMaps(rawGroupTree.value))
const groupById = computed(() => groupMaps.value.groupById)

function mergeDevices(items: ScopeCamera[]) {
  deviceMap.value = mergeDeviceEntries(deviceMap.value, items)
}

watch(
  () => props.initialCameras,
  (items) => {
    if (items?.length) mergeDevices(items)
  },
  { immediate: true },
)

const devicesByGroup = computed(() =>
  groupDevicesByGroup(deviceMap.value.values(), groupById.value),
)
const nodes = computed<ScopeTreeNode[]>(() =>
  buildScopeTreeNodes(rawGroupTree.value, devicesByGroup.value, groupPages.value),
)

const selectedGroupSet = computed(() => new Set(selectedGroups.value))
const selectedDeviceSet = computed(() => new Set(selectedDevices.value))

function isGroupCovered(groupId: string | null | undefined): boolean {
  return isGroupCoveredBy(groupId, selectedGroupSet.value, groupById.value, props.allMode)
}

function isCameraCovered(node: ScopeTreeNode): boolean {
  return node.groupIds?.some(isGroupCovered) ?? false
}

function isCameraChecked(node: ScopeTreeNode): boolean {
  if (props.allMode) return true
  if (isDirectDevice(node)) return true
  return isCameraCovered(node)
}

function isDirectDevice(node: ScopeTreeNode): boolean {
  return !!node.deviceId && selectedDeviceSet.value.has(node.deviceId)
}

function isInheritedDevice(node: ScopeTreeNode): boolean {
  return !isDirectDevice(node) && isCameraCovered(node)
}

function groupCheckState(node: ScopeTreeNode): { checked: boolean; indeterminate: boolean } {
  return computeGroupCheckState(node.groupId, {
    allMode: props.allMode,
    selectedGroupSet: selectedGroupSet.value,
    selectedDeviceSet: selectedDeviceSet.value,
    groupById: groupById.value,
    byGroup: devicesByGroup.value.byGroup,
  })
}

async function load() {
  groupPages.value = {}
  deviceMap.value = mergeDeviceEntries(new Map(), props.initialCameras)
  await run(
    () => Promise.all([getScopeGroupTree(), getScopeCameras({ page: 1, size: 100 })]),
    ([groupResult, cameraResult]) => {
      groups.value = groupResult
      mergeDevices(cameraResult.items)
      groupPages.value = {
        ...groupPages.value,
        '': { page: 1, total: cameraResult.total, loading: false, error: null },
      }
    },
  )
}

async function loadGroupPage(groupId: string, more = false) {
  const previous = groupPages.value[groupId]
  if (previous?.loading || (!more && previous && !previous.error)) return
  if (more && previous && !previous.error && previous.page * 100 >= previous.total) return
  const page = (previous?.page ?? 0) + 1
  groupPages.value = {
    ...groupPages.value,
    [groupId]: {
      page: previous?.page ?? 0,
      total: previous?.total ?? 0,
      loading: true,
      error: null,
    },
  }
  const active = captureScope()
  const generation = revision()
  const current = () => active() && revision() === generation
  try {
    const result = await getScopeCameras({ page, size: 100, ...(groupId ? { groupId } : {}) })
    if (!current()) return
    mergeDevices(result.items)
    groupPages.value = {
      ...groupPages.value,
      [groupId]: { page, total: result.total, loading: false, error: null },
    }
  } catch (cause) {
    if (!current()) return
    groupPages.value = {
      ...groupPages.value,
      [groupId]: {
        page: previous?.page ?? 0,
        total: previous?.total ?? 0,
        loading: false,
        error: cause,
      },
    }
  }
}

function handleNodeExpand(data: ScopeTreeNode) {
  if (data.kind === 'group') {
    if (!expandedKeys.value.includes(data.key)) {
      expandedKeys.value = [...expandedKeys.value, data.key]
    }
    void loadGroupPage(data.groupId)
  }
}

function handleNodeCollapse(data: ScopeTreeNode) {
  expandedKeys.value = expandedKeys.value.filter((key) => key !== data.key)
}

function applyGroupToggle(groupId: string) {
  if (props.disabled || props.allMode || loading.value) return
  const ids = new Set(selectedGroups.value)
  if (ids.has(groupId)) {
    ids.delete(groupId)
  } else {
    if (ids.size >= 200 || isGroupCovered(groupId)) return
    ids.add(groupId)
  }
  selectedGroups.value = [...ids]
}

async function toggle(data: ScopeTreeNode) {
  if (props.disabled || props.allMode || loading.value) return
  if (data.kind === 'action') return
  if (data.kind === 'camera') {
    toggleCamera(data, !isDirectDevice(data))
    return
  }
  applyGroupToggle(data.groupId)
  await nextTick()
  syncTreeCheckStates()
}

function toggleCamera(node: ScopeTreeNode, checked: unknown) {
  const id = node.deviceId
  if (props.disabled || props.allMode || loading.value || !id || isInheritedDevice(node)) return
  const ids = new Set(selectedDevices.value)
  if (checked) {
    if (ids.size >= 2000 && !ids.has(id)) return
    ids.add(id)
  } else {
    ids.delete(id)
  }
  selectedDevices.value = [...ids]
}

function setAllExpanded(open: boolean) {
  const keys = [...groupById.value.keys()]
  expandedKeys.value = open ? keys : []
  for (const key of keys) {
    const node = tree.value?.getNode(key)
    if (open) node?.expand()
    else node?.collapse()
  }
}

function syncTreeCheckStates(syncSelectedGroups = true) {
  if (syncSelectedGroups) tree.value?.setCheckedKeys(selectedGroups.value)
  const visit = (items: ScopeTreeNode[]) => {
    for (const item of items) {
      if (item.kind === 'group') {
        const state = groupCheckState(item)
        const treeNode = tree.value?.getNode?.(item.key) as
          { checked?: boolean; indeterminate?: boolean } | undefined
        if (treeNode) {
          treeNode.checked = state.checked
          treeNode.indeterminate = state.indeterminate
        }
        visit(item.children)
      }
    }
  }
  visit(nodes.value)
}

watch([selectedGroups, nodes], async () => {
  await nextTick()
  syncTreeCheckStates()
  tree.value?.filter(term.value.trim())
})
watch(selectedDevices, async () => {
  await nextTick()
  syncTreeCheckStates(false)
})
watch(term, (value) => {
  const keyword = value.trim()
  tree.value?.filter(keyword)
  if (!keyword) {
    for (const key of groupById.value.keys()) {
      const node = tree.value?.getNode(key)
      if (expandedKeys.value.includes(key)) node?.expand()
      else node?.collapse()
    }
  }
})
onMounted(load)
</script>

<template>
  <div class="group-grant-tree">
    <div class="group-grant-tree__toolbar">
      <ElInput
        v-model="term"
        class="group-grant-tree__search"
        clearable
        placeholder="搜索分组或相机名称"
        aria-label="搜索授权分组"
      />
      <div class="group-grant-tree__actions">
        <ElButton link type="primary" :disabled="!groups.length" @click="setAllExpanded(true)"
          >展开全部</ElButton
        >
        <ElButton link :disabled="!groups.length" @click="setAllExpanded(false)">收起全部</ElButton>
      </div>
    </div>
    <RequestError :error="error" />
    <ElButton v-if="error" link :loading="loading" @click="load">重新读取分组</ElButton>
    <div v-loading="loading" class="group-grant-tree__body">
      <ElTree
        ref="tree"
        :data="nodes"
        node-key="key"
        show-checkbox
        check-strictly
        :indent="18"
        :default-expanded-keys="expandedKeys"
        :auto-expand-parent="false"
        :expand-on-click-node="true"
        :default-checked-keys="selectedGroups"
        :props="{
          label: 'name',
          children: 'children',
          disabled: (data) =>
            disabled ||
            allMode ||
            loading ||
            data.kind !== 'group' ||
            (!selectedGroupSet.has(String(data.groupId)) &&
              (selectedGroups.length >= 200 || isGroupCovered(data.groupId))),
        }"
        :filter-node-method="
          (value: string, data) =>
            !value ||
            (data.kind === 'action' && !data.groupId) ||
            String(data.path).toLocaleLowerCase().includes(value.toLocaleLowerCase()) ||
            String(data.name).toLocaleLowerCase().includes(value.toLocaleLowerCase())
        "
        empty-text="暂无可授权相机分组"
        aria-label="分组授权树"
        @check="toggle"
        @node-expand="handleNodeExpand"
        @node-collapse="handleNodeCollapse"
      >
        <template #default="{ data }">
          <span v-if="data.kind === 'group'" class="group-grant-node" :title="data.path">
            <span class="group-grant-node__name">{{ data.name }}</span>
            <small class="group-grant-node__count">{{ data.cameraCount ?? '—' }} 台相机</small>
          </span>
          <span v-else-if="data.kind === 'action'" class="group-grant-action">
            <ElButton
              link
              type="primary"
              :loading="groupPages[data.groupId]?.loading"
              @click.stop="loadGroupPage(data.groupId, true)"
            >
              {{ data.name }}
            </ElButton>
          </span>
          <span
            v-else
            class="camera-grant-node"
            :title="data.path"
            @click.stop="toggleCamera(data, !isDirectDevice(data))"
          >
            <ElCheckbox
              :model-value="isCameraChecked(data)"
              :disabled="
                disabled ||
                allMode ||
                loading ||
                isInheritedDevice(data) ||
                (!isDirectDevice(data) && selectedDevices.length >= 2000)
              "
              :aria-label="`选择 ${data.name}`"
              @click.stop
              @update:model-value="toggleCamera(data, $event)"
            />
            <span class="camera-grant-node__name">
              {{ data.name }}{{ data.lifecycle === 'DISABLED' ? '（已停用，保留授权）' : '' }}
            </span>
            <small v-if="isInheritedDevice(data)">由分组授权</small>
          </span>
        </template>
      </ElTree>
    </div>
  </div>
</template>

<style scoped>
.group-grant-tree__toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.group-grant-tree__search {
  flex: 1 1 240px;
}
.group-grant-tree__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.group-grant-tree__body {
  min-height: 320px;
  max-height: min(56dvh, 460px);
  margin-top: 12px;
  padding: 6px;
  border: 1px solid var(--border-subtle);
  border-radius: 6px;
  background: #fff;
  overflow: auto;
}
.group-grant-tree :deep(.el-tree) {
  background: transparent;
  --el-tree-node-content-height: 38px;
}
.group-grant-tree :deep(.el-tree-node__content) {
  padding-right: 10px;
  border-radius: 4px;
}
.group-grant-tree :deep(.el-tree-node__content:has(.camera-grant-node) > .el-checkbox),
.group-grant-tree :deep(.el-tree-node__content:has(.group-grant-action) > .el-checkbox) {
  display: none;
}
.group-grant-node,
.camera-grant-node {
  display: flex;
  align-items: center;
  min-width: 0;
  flex: 1;
  gap: 8px;
}
.group-grant-node__name {
  flex: 1;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text-primary);
}
.camera-grant-node__name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text-primary);
}
.group-grant-node__count {
  flex-shrink: 0;
  padding: 1px 8px;
  border-radius: 10px;
  background: var(--surface-muted);
  color: var(--text-secondary);
  font-size: 12px;
}
</style>

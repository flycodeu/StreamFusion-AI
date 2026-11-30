<script setup lang="ts">
import { computed, nextTick, onScopeDispose, ref, watch } from 'vue'
import { ElButton, ElCheckbox, ElInput, ElTree, vLoading } from 'element-plus'
import { Folder, Search, VideoCamera } from '@element-plus/icons-vue'
import { inspectPlanTargets } from '../../api/camera-status/planTargets'
import type { PatrolDevice, PlanTarget } from '../../api/camera-status/planTargets'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'
import type { GroupNode } from '../camera-groups/tree'
import { addressText } from '../camera/address'
import { deviceStatus } from './deviceStatus'
import { changePatrolSelection } from './patrolSelection'
import { usePatrolDevicePages } from './usePatrolDevicePages'
import './plan-camera-picker.css'

const props = withDefaults(
  defineProps<{
    disabled: boolean
    mode?: 'PAGE' | 'ALL' | 'PLAN' | 'GROUPS'
    targets?: PlanTarget[]
    totalCount?: number | null
    inspecting?: boolean
    rangeReady?: boolean
    groups?: GroupNode[]
    checkedGroups?: string[]
    groupError?: unknown
  }>(),
  { mode: 'PAGE', rangeReady: true, targets: () => [], groups: () => [], checkedGroups: () => [] },
)
const emit = defineEmits<{
  manual: [keys: string[]]
  groups: [keys: string[]]
  all: []
  resolving: [value: boolean]
  reloadGroups: []
}>()
const selected = defineModel<string[]>({ required: true })
interface PickerNode {
  key: string
  kind: 'all' | 'group' | 'camera' | 'action'
  label: string
  groupId?: string
  camera?: PatrolDevice
  children: PickerNode[]
}
const tree = ref<InstanceType<typeof ElTree>>()
const name = ref('')
const groupRanges = ref(new Map<string, string[]>())
const resolving = ref(false)
const loadError = ref<unknown>(null)
const selectionNotice = ref('')
const expanded = new Set(['all'])
const capture = usePageScope()
const rangeReady = computed(() => props.rangeReady && (props.mode === 'PAGE' || !props.inspecting))
const activeKeys = computed(() => {
  if (props.mode === 'PAGE') return selected.value
  if (props.inspecting) return []
  // Once all group selections are removed, an old preview must not keep
  // camera rows checked while the parent is settling the empty range.
  if (props.mode === 'GROUPS' && !props.checkedGroups.length) return []
  return props.targets.map((target) => target.deviceId)
})
const activeSet = computed(() => new Set(activeKeys.value))
// Resolving a range is a background refresh. Keep the tree interactive so a quick
// select/cancel sequence can supersede the previous request without a disabled flash.
const locked = computed(() => props.disabled)
const { pages, searchPage, searching, loadGroup, searchMore } = usePatrolDevicePages(
  name,
  locked,
  loadError,
)
const groupIndex = computed(() => {
  const index = new Map<string, GroupNode>()
  const visit = (groups: GroupNode[]) => {
    for (const group of groups) {
      index.set(group.groupId, group)
      visit(group.children)
    }
  }
  visit(props.groups)
  return index
})
// Count each device once per ancestor, even when it belongs to sibling groups.
const selectedGroupCounts = computed(() => {
  const counts = new Map<string, number>()
  for (const target of props.targets) {
    if (!activeSet.value.has(target.deviceId)) continue
    const ancestors = new Set<string>()
    for (const id of target.groupIds ?? []) {
      let group = groupIndex.value.get(id)
      for (let depth = 0; group && depth < 16; depth++) {
        ancestors.add(group.groupId)
        group = group.parentId ? groupIndex.value.get(group.parentId) : undefined
      }
    }
    for (const id of ancestors) counts.set(id, (counts.get(id) ?? 0) + 1)
  }
  return counts
})
const allChecked = computed(
  () =>
    props.mode === 'ALL' ||
    (rangeReady.value &&
      props.totalCount != null &&
      props.totalCount > 0 &&
      activeSet.value.size === props.totalCount &&
      props.targets.length === props.totalCount &&
      props.targets.every(
        (target) =>
          activeSet.value.has(target.deviceId) && target.reasonCode !== 'TARGET_UNAVAILABLE',
      )),
)
const groupStates = computed(
  () => new Map([...groupIndex.value.keys()].map((id) => [id, groupState(id)])),
)
let selectionRevision = 0
let synchronizing = false

function contains(parentId: string, groupId: string) {
  let group = groupIndex.value.get(groupId)
  for (let depth = 0; group && depth < 16; depth++) {
    if (group.groupId === parentId) return true
    group = group.parentId ? groupIndex.value.get(group.parentId) : undefined
  }
  return false
}
function covered(groupId: string) {
  return (
    props.mode === 'ALL' ||
    (props.mode === 'GROUPS' && props.checkedGroups.some((id) => contains(id, groupId)))
  )
}
function groupState(groupId: string) {
  if (covered(groupId)) return { checked: true, partial: false }
  if (props.mode === 'GROUPS') {
    return {
      checked: false,
      partial: props.checkedGroups.some((id) => contains(groupId, id)),
    }
  }
  const range = groupRanges.value.get(groupId)
  if (range?.length) {
    const count = range.filter((key) => activeSet.value.has(key)).length
    if (count === range.length) return { checked: true, partial: false }
    if (count) return { checked: false, partial: true }
  }
  const selectedCount = selectedGroupCounts.value.get(groupId) ?? 0
  const total = groupIndex.value.get(groupId)?.visibleDeviceCount
  if (selectedCount && total != null && selectedCount === total)
    return { checked: true, partial: false }
  const hasSelectedChild =
    selectedCount > 0 ||
    [...pages.value].some(
      ([id, page]) =>
        contains(groupId, id) && page.items.some((camera) => activeSet.value.has(camera.deviceId)),
    ) ||
    searchPage.value.items.some(
      (camera) =>
        activeSet.value.has(camera.deviceId) && camera.groupIds.some((id) => contains(groupId, id)),
    )
  return { checked: false, partial: hasSelectedChild }
}
function cameraNode(camera: PatrolDevice, parent: string): PickerNode {
  return {
    key: `${parent}:${camera.deviceId}`,
    kind: 'camera',
    label: camera.name,
    camera,
    children: [],
  }
}
function actionNode(groupId: string, label: string, actionable = true): PickerNode {
  return {
    key: `action:${groupId}`,
    kind: 'action',
    label,
    groupId: actionable ? groupId : undefined,
    children: [],
  }
}
const nodes = computed<PickerNode[]>(() => {
  const build = (groups: GroupNode[]): PickerNode[] =>
    groups.flatMap((group): PickerNode[] => {
      const page = pages.value.get(group.groupId)
      const cameras = searching.value
        ? searchPage.value.items.filter((camera) => camera.groupIds.includes(group.groupId))
        : (page?.items ?? [])
      const children = [
        ...build(group.children),
        ...cameras.map((camera) => cameraNode(camera, group.groupId)),
      ]
      if (searching.value && !children.length) return []
      if (!searching.value) {
        if (!page?.page || page.error || page.loading || page.page * 50 < page.total) {
          const label = page?.loading
            ? '正在加载…'
            : page?.error
              ? '加载失败，点击重试'
              : page?.page
                ? `加载更多（${page.items.length} / ${page.total}）`
                : '展开加载相机'
          children.push(actionNode(group.groupId, label))
        } else if (!children.length) {
          children.push(actionNode(group.groupId, '暂无可选相机', false))
        }
      }
      return [
        {
          key: `group:${group.groupId}`,
          kind: 'group',
          label: group.name,
          groupId: group.groupId,
          children,
        },
      ]
    })
  const children = build(props.groups)
  if (searching.value) {
    children.push(
      ...searchPage.value.items
        .filter((camera) => !camera.groupIds.some((id) => groupIndex.value.has(id)))
        .map((camera) => cameraNode(camera, 'search')),
    )
    const page = searchPage.value
    if (page.error || page.loading || page.page * 20 < page.total) {
      const label = page.loading
        ? '正在搜索…'
        : page.error
          ? '搜索失败，点击重试'
          : `加载更多（${page.items.length} / ${page.total}）`
      children.push(actionNode('search', label))
    } else if (!children.length) {
      children.push(actionNode('search', '没有匹配的相机', false))
    }
  } else if (!children.length && !props.groupError) {
    children.push(actionNode('empty', '暂无可选分组', false))
  }
  return [{ key: 'all', kind: 'all', label: '全部相机', children }]
})

watch(
  [() => props.targets, () => props.checkedGroups, () => props.mode, () => props.inspecting],
  () => {
    if (
      !props.inspecting &&
      props.mode === 'GROUPS' &&
      props.checkedGroups.length === 1 &&
      props.targets.length
    ) {
      groupRanges.value.set(
        props.checkedGroups[0]!,
        props.targets.map((target) => target.deviceId),
      )
    }
  },
)
interface ExpandableNode {
  expanded: boolean
  expand(): void
  collapse(): void
}
function expand(data: PickerNode) {
  if (synchronizing || searching.value) return
  expanded.add(data.key)
  if (data.kind === 'group' && !pages.value.get(data.groupId!)?.page) void loadGroup(data.groupId!)
}
function collapse(data: PickerNode) {
  if (!synchronizing && !searching.value) expanded.delete(data.key)
}
function clickNode(data: PickerNode, node?: ExpandableNode) {
  if (data.kind === 'action') {
    if (data.groupId === 'search') void searchMore()
    else if (data.groupId) void loadGroup(data.groupId)
  } else if (data.kind !== 'camera' && node) {
    if (node.expanded) {
      node.collapse()
      collapse(data)
    } else {
      node.expand()
      expand(data)
    }
  }
}
function toggleTreeNode(data: PickerNode) {
  if (data.kind === 'camera') {
    toggleCamera(data.camera!.deviceId, !activeSet.value.has(data.camera!.deviceId))
    return
  }
  if (data.kind === 'action') {
    clickNode(data)
    return
  }
  const node = tree.value?.getNode(data.key) as ExpandableNode | undefined
  if (node) clickNode(data, node)
}
watch(
  nodes,
  async () => {
    await nextTick()
    synchronizing = true
    const sync = (items: PickerNode[]) => {
      for (const item of items) {
        if (!item.children.length) continue
        const node = tree.value?.getNode(item.key)
        if (searching.value || expanded.has(item.key)) node?.expand()
        else node?.collapse()
        sync(item.children)
      }
    }
    sync(nodes.value)
    synchronizing = false
  },
  { immediate: true },
)

function toggleCamera(key: string, value: unknown) {
  if (locked.value || !rangeReady.value) return
  invalidateSelection()
  const keys = changePatrolSelection(activeKeys.value, [key], Boolean(value))
  if (keys.length > 2000) return
  // 逐台调整保留完整已核对范围，沿用PAGE语义，避免提交残留groupIds。
  selectionNotice.value = ''
  if (props.mode === 'PAGE') selected.value = keys
  else emit('manual', keys)
}
async function toggleGroup(groupId: string, value: unknown) {
  if (locked.value) return
  invalidateSelection()
  selectionNotice.value = ''
  if (value && (props.mode === 'GROUPS' || (props.mode === 'PAGE' && !activeKeys.value.length))) {
    const ids = props.checkedGroups.filter((id) => !contains(groupId, id))
    if (ids.length >= 100) {
      selectionNotice.value = '单次最多选择 100 个分组'
      return
    }
    emit('groups', [...ids, groupId])
    return
  }
  if (!value && props.mode === 'GROUPS' && props.checkedGroups.includes(groupId)) {
    emit(
      'groups',
      props.checkedGroups.filter((id) => !contains(groupId, id)),
    )
    return
  }
  if (!rangeReady.value) {
    selectionNotice.value = '当前范围未核对成功，请重新核对或清空后选择'
    return
  }
  const revision = ++selectionRevision,
    active = capture()
  resolving.value = true
  emit('resolving', true)
  loadError.value = null
  try {
    // 混合增选或从整组排除子组时，先解析完整分组，再合并为固定设备范围。
    const result = await inspectPlanTargets({ scope: 'GROUPS', groupIds: [groupId] })
    if (!active() || revision !== selectionRevision) return
    if (result.limitExceeded) {
      selectionNotice.value = '该分组超过 2000 台，请缩小选择范围'
      return
    }
    const range = result.targets.map((target) => target.deviceId)
    const keys = changePatrolSelection(activeKeys.value, range, Boolean(value))
    if (keys.length > 2000) {
      selectionNotice.value = '单个任务最多选择 2000 台相机'
      return
    }
    groupRanges.value.set(groupId, range)
    emit('manual', keys)
  } catch (cause) {
    if (active() && revision === selectionRevision) loadError.value = cause
  } finally {
    if (active() && revision === selectionRevision) {
      resolving.value = false
      emit('resolving', false)
    }
  }
}
function invalidateSelection() {
  ++selectionRevision
  if (resolving.value) {
    resolving.value = false
    emit('resolving', false)
  }
}
function toggleAll(value: unknown) {
  if (locked.value) return
  invalidateSelection()
  groupRanges.value.clear()
  selectionNotice.value = ''
  if (value) emit('all')
  else emit('manual', [])
}
function clear() {
  if (locked.value) return
  invalidateSelection()
  groupRanges.value.clear()
  selectionNotice.value = ''
  if (props.mode === 'PAGE') selected.value = []
  else emit('manual', [])
}
onScopeDispose(() => {
  ++selectionRevision
})
</script>

<template>
  <section class="camera-picker" aria-label="选择巡检相机">
    <div class="tree-shell">
      <header class="picker-toolbar">
        <ElInput
          v-model="name"
          class="camera-search"
          :prefix-icon="Search"
          clearable
          :disabled="locked"
          maxlength="128"
          placeholder="搜索相机名称 / IP"
          aria-label="搜索巡检相机"
        />
        <div class="selection-summary" aria-live="polite">
          <span class="selection-pill">
            <template v-if="!rangeReady">待核对设备数</template>
            <template v-else
              >已选 <strong>{{ activeKeys.length }}</strong> 台</template
            >
          </span>
          <ElButton
            link
            :disabled="
              locked ||
              (!activeKeys.length && !checkedGroups.length && mode !== 'ALL' && mode !== 'PLAN')
            "
            @click="clear"
            >清空</ElButton
          >
        </div>
      </header>
      <div class="tree-grid">
        <div class="tree-header" aria-hidden="true">
          <span class="tree-heading">分组 / 相机名称</span>
          <div class="tree-meta">
            <span class="address-heading">IP / 主机地址</span>
            <span class="status-heading">当前状态</span>
          </div>
        </div>
        <div
          v-loading="searchPage.loading && !searchPage.items.length"
          class="tree-scroll"
          :aria-busy="resolving || searchPage.loading"
        >
          <div
            v-if="groupError || searchPage.error || loadError || selectionNotice"
            class="tree-feedback"
          >
            <RequestError :error="groupError || searchPage.error || loadError" />
            <ElButton v-if="groupError" link :disabled="locked" @click="emit('reloadGroups')"
              >重新加载分组</ElButton
            >
            <p v-if="selectionNotice" class="selection-notice" role="alert">
              {{ selectionNotice }}
            </p>
          </div>
          <ElTree
            ref="tree"
            class="picker-tree"
            :data="nodes"
            node-key="key"
            :indent="22"
            :props="{ label: 'label', children: 'children' }"
            :default-expanded-keys="['all']"
            :expand-on-click-node="false"
            empty-text="暂无可选相机"
            aria-label="分组相机选择树"
            @node-click="clickNode"
            @node-expand="expand"
            @node-collapse="collapse"
          >
            <template #default="{ data }">
              <span v-if="data.kind === 'action'" class="tree-action">
                <ElButton
                  link
                  :disabled="
                    locked ||
                    !data.groupId ||
                    (data.groupId === 'search'
                      ? searchPage.loading
                      : pages.get(data.groupId)?.loading)
                  "
                  @click.stop="clickNode(data)"
                  >{{ data.label }}</ElButton
                >
              </span>
              <div
                v-else
                class="tree-row"
                :class="{ 'is-selected': data.camera && activeSet.has(data.camera.deviceId) }"
                @click.stop="toggleTreeNode(data)"
              >
                <div class="tree-main">
                  <ElCheckbox
                    v-if="data.kind === 'all'"
                    :model-value="allChecked"
                    :indeterminate="
                      !allChecked && (activeKeys.length > 0 || checkedGroups.length > 0)
                    "
                    :disabled="locked"
                    aria-label="选择全部已授权相机"
                    @click.stop
                    @update:model-value="toggleAll"
                  />
                  <ElCheckbox
                    v-else-if="data.kind === 'group'"
                    :model-value="groupStates.get(data.groupId)?.checked"
                    :indeterminate="groupStates.get(data.groupId)?.partial"
                    :disabled="locked"
                    :aria-label="`选择 ${data.label} 分组及子分组全部相机`"
                    @click.stop
                    @update:model-value="toggleGroup(data.groupId, $event)"
                  />
                  <ElCheckbox
                    v-else
                    :model-value="activeSet.has(data.camera.deviceId)"
                    :disabled="
                      locked ||
                      !rangeReady ||
                      (!activeSet.has(data.camera.deviceId) && activeKeys.length >= 2000)
                    "
                    :aria-label="`选择 ${data.label}`"
                    @click.stop
                    @update:model-value="toggleCamera(data.camera.deviceId, $event)"
                  />
                  <component
                    :is="data.kind === 'camera' ? VideoCamera : Folder"
                    class="tree-icon"
                    aria-hidden="true"
                  />
                  <span
                    class="tree-label"
                    :class="{ 'group-label': data.kind !== 'camera' }"
                    :title="data.label"
                    >{{ data.label }}</span
                  >
                </div>
                <div v-if="data.camera" class="tree-meta">
                  <span class="camera-address" :title="addressText(data.camera.accessAddress)">{{
                    addressText(data.camera.accessAddress)
                  }}</span>
                  <span
                    class="camera-status"
                    :class="{ 'is-online': deviceStatus(data.camera).tone === 'success' }"
                    :title="deviceStatus(data.camera).label"
                  >
                    <span class="status-dot" aria-hidden="true" />
                    <span class="camera-status-label">{{ deviceStatus(data.camera).label }}</span>
                  </span>
                </div>
              </div>
            </template>
          </ElTree>
        </div>
      </div>
    </div>
  </section>
</template>

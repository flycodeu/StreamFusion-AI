<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElButton, ElTree } from 'element-plus'
import { Folder, VideoCamera, VideoPlay } from '@element-plus/icons-vue'
import type { PreviewChannel, PreviewDevice } from '../api/types'
import type { CameraGroup } from '../../camera/groups/api/types'
import { buildPreviewTree, type PreviewCatalogNode } from './catalog-tree'
import type { PreviewChildPage } from './usePreviewCatalog'

const props = defineProps<{
  devices: PreviewDevice[]
  pages: ReadonlyMap<string, PreviewChildPage>
  groups: CameraGroup[]
  searching: boolean
}>()
const emit = defineEmits<{
  expandDevice: [deviceId: string]
  moreChannels: [deviceId: string]
  channel: [channel: PreviewChannel]
}>()
const tree = ref<InstanceType<typeof ElTree>>()
const nodes = computed(() => buildPreviewTree(props.devices, props.groups, props.pages))
const expanded = new Set<string>()
const searchExpanded = new Set<string>()
let synchronizing = false
interface ExpandableNode {
  expanded: boolean
  expand(): void
  collapse(): void
}
function select(data: PreviewCatalogNode, node: ExpandableNode) {
  if (data.kind === 'group' || data.kind === 'device') {
    const open = !node.expanded
    if (open) {
      node.expand()
      if (data.kind === 'device') emit('expandDevice', data.device.deviceId)
    } else node.collapse()
    remember(data, open)
  } else if (data.kind === 'channel') emit('channel', data.channel)
}
function onExpand(data: PreviewCatalogNode) {
  remember(data, true)
  if (data.kind === 'device' && !synchronizing) emit('expandDevice', data.device.deviceId)
}
function onCollapse(data: PreviewCatalogNode) {
  remember(data, false)
}
function remember(data: PreviewCatalogNode, open: boolean) {
  if (synchronizing) return
  const current = props.searching ? searchExpanded : expanded
  if (open) current.add(data.key)
  else current.delete(data.key)
}
watch(
  [nodes, () => props.searching],
  async () => {
    await nextTick()
    synchronizing = true
    const sync = (items: PreviewCatalogNode[]) => {
      for (const item of items) {
        if (!item.children.length) continue
        const node = tree.value?.getNode(item.key)
        if (
          props.searching
            ? item.kind === 'group' || searchExpanded.has(item.key)
            : expanded.has(item.key)
        )
          node?.expand()
        else node?.collapse()
        sync(item.children)
      }
    }
    sync(nodes.value)
    synchronizing = false
  },
  { immediate: true },
)
</script>

<template>
  <ElTree
    ref="tree"
    class="preview-camera-tree"
    :data="nodes"
    node-key="key"
    :props="{ label: 'label', children: 'children' }"
    :expand-on-click-node="false"
    highlight-current
    empty-text="暂无可见相机"
    aria-label="相机分组树"
    @node-click="select"
    @node-expand="onExpand"
    @node-collapse="onCollapse"
  >
    <template #default="{ data }">
      <ElButton
        v-if="data.kind === 'action'"
        link
        type="primary"
        :disabled="data.loading"
        @click.stop="emit('moreChannels', data.deviceId)"
        >{{ data.label }}</ElButton
      >
      <span v-else class="catalog-node" :class="`catalog-${data.kind}`" :title="data.label">
        <component
          :is="data.kind === 'group' ? Folder : data.kind === 'device' ? VideoCamera : VideoPlay"
          class="catalog-icon"
        />
        <span class="catalog-label">{{ data.label }}</span>
        <small v-if="data.kind === 'device'">{{ data.device.channelCount }} 路</small>
      </span>
    </template>
  </ElTree>
</template>

<style scoped>
.preview-camera-tree {
  background: transparent;
  color: var(--preview-ink);
  --el-tree-node-content-height: 36px;
  --el-tree-node-hover-bg-color: var(--preview-hover);
}
.preview-camera-tree :deep(.el-tree-node__content) {
  border-radius: 6px;
  padding-right: 8px;
  margin-bottom: 1px;
  transition: background-color 120ms ease;
}
.preview-camera-tree :deep(.el-tree-node__expand-icon) {
  color: var(--preview-muted);
}
.preview-camera-tree :deep(.el-tree-node__expand-icon.is-leaf) {
  color: transparent;
}
.preview-camera-tree :deep(.is-current > .el-tree-node__content) {
  background: #eff6ff;
  color: #1d4ed8;
}
.catalog-node {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 0;
}
.catalog-label {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}
.catalog-group .catalog-label {
  font-weight: 600;
  color: #0f172a;
}
.catalog-icon {
  width: 15px;
  height: 15px;
  flex-shrink: 0;
  color: var(--preview-muted);
}
.catalog-device .catalog-icon {
  color: var(--preview-accent);
}
.catalog-channel .catalog-icon {
  color: #0ea5e9;
}
.catalog-node small {
  display: inline-flex;
  align-items: center;
  padding: 1px 6px;
  border-radius: 999px;
  background: #f1f5f9;
  color: #64748b;
  font-size: 11px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.catalog-channel small {
  background: #fef3c7;
  color: #b45309;
}
@media (pointer: coarse) {
  .preview-camera-tree {
    --el-tree-node-content-height: 44px;
  }
}
</style>

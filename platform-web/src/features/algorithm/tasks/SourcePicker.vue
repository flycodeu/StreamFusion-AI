<script setup lang="ts">
/* global HTMLElement, MouseEvent, KeyboardEvent, Node, document */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  ElButton,
  ElEmpty,
  ElIcon,
  ElInput,
  ElOption,
  ElPopover,
  ElSelect,
  ElTree,
  vLoading,
} from 'element-plus'
import {
  ArrowDown,
  Check,
  Folder,
  Lock,
  Refresh,
  Search,
  VideoCamera,
  VideoPlay,
} from '@element-plus/icons-vue'
import RequestError from '../../../components/feedback/RequestError.vue'
import type { CameraGroup } from '../../camera/groups/api/types'
import {
  getPreviewChannel,
  getPreviewDeviceChannels,
  getPreviewDevices,
} from '../../preview/api/api'
import type { PreviewChannel, PreviewDevice } from '../../preview/api/types'
import { buildPreviewTree, type PreviewCatalogNode } from '../../preview/catalog/catalog-tree'
import type { PreviewChildPage } from '../../preview/catalog/usePreviewCatalog'
import { formatProfileSummary } from './model'

const props = defineProps<{
  cameraId: string
  profileId: string | null
  fixed: boolean
}>()

const emit = defineEmits<{
  source: [channel: PreviewChannel, profile: string | null]
  loaded: [channel: PreviewChannel]
}>()

const popoverVisible = ref(false)
const triggerRef = ref<HTMLElement>()
const popoverBodyRef = ref<HTMLElement>()
const popoverRef = ref<InstanceType<typeof ElPopover>>()
const treeRef = ref<InstanceType<typeof ElTree>>()

const devices = ref<PreviewDevice[]>([])
const groups = ref<CameraGroup[]>([])
const childPages = ref(new Map<string, PreviewChildPage>())
const channel = ref<PreviewChannel | null>(null)
const query = ref('')
const loadedQuery = ref('')
const devicePage = ref(0)
const deviceTotal = ref(0)
const loadingDevices = ref(false)
const directoryError = ref<unknown>()
const channelError = ref<unknown>()
const profileSelect = ref<InstanceType<typeof ElSelect>>()
const matchesQuery = computed(
  () => devicePage.value > 0 && loadedQuery.value === query.value.trim(),
)
const stale = computed(
  () => matchesQuery.value && devices.value.length > 0 && !!directoryError.value,
)
const failedAppend = ref(false)

const expandedKeys = new Set<string>()
let synchronizingTree = false
let deviceSeq = 0
let sourceSeq = 0
let searchTimer: ReturnType<typeof globalThis.setTimeout> | undefined

const searching = computed(() => Boolean(query.value.trim()))
const hasMoreDevices = computed(
  () => loadedQuery.value === query.value.trim() && devices.value.length < deviceTotal.value,
)
const treeNodes = computed(() =>
  matchesQuery.value ? buildPreviewTree(devices.value, groups.value, childPages.value) : [],
)

const displayBreadcrumb = computed(() => {
  if (!channel.value) return ''
  return channel.value.deviceName
    ? `${channel.value.deviceName} / ${channel.value.name}`
    : channel.value.name
})

const selectedProfileOptions = computed(() => channel.value?.profiles ?? [])

async function loadDevices(append = false) {
  globalThis.clearTimeout(searchTimer)
  const seq = ++deviceSeq
  const name = query.value.trim()
  const nextPage = append ? devicePage.value + 1 : 1
  if (!append && !matchesQuery.value) childPages.value = new Map()
  loadingDevices.value = true
  directoryError.value = undefined
  failedAppend.value = false
  try {
    const r = await getPreviewDevices({ page: nextPage, size: 50, name: name || undefined })
    if (seq !== deviceSeq) return
    if (!append) childPages.value = new Map()
    const merged = append ? [...devices.value, ...r.items] : r.items
    devices.value = [...new Map(merged.map((d) => [d.deviceId, d])).values()]
    groups.value = r.groups
    devicePage.value = r.page
    deviceTotal.value = r.total
    loadedQuery.value = name
    const first = treeNodes.value[0]
    if (!name && !append && !expandedKeys.size && first?.kind === 'group')
      expandedKeys.add(first.key)
  } catch (e) {
    if (seq === deviceSeq) {
      directoryError.value = e
      failedAppend.value = append
    }
  } finally {
    if (seq === deviceSeq) loadingDevices.value = false
  }
}

async function loadDeviceChannels(deviceId: string, append = false) {
  const map = new Map(childPages.value)
  const existing = map.get(deviceId) ?? {
    channels: [],
    page: 0,
    total: 0,
    loading: false,
    failed: false,
  }
  if (existing.loading) return
  if (!append && existing.page > 0 && !existing.failed) return
  if (append && existing.channels.length >= existing.total && existing.page > 0) return

  const nextState: PreviewChildPage = { ...existing, loading: true, failed: false }
  map.set(deviceId, nextState)
  childPages.value = map
  const requested = childPages.value.get(deviceId)

  try {
    const r = await getPreviewDeviceChannels(deviceId, {
      page: existing.page + 1,
      size: 50,
    })
    if (childPages.value.get(deviceId) !== requested) return
    const latest = new Map(childPages.value)
    const cur = latest.get(deviceId)
    if (!cur) return
    const merged = [...cur.channels, ...r.items]
    latest.set(deviceId, {
      channels: [...new Map(merged.map((c) => [c.channelId, c])).values()],
      page: r.page,
      total: r.total,
      loading: false,
      failed: false,
    })
    childPages.value = latest
  } catch {
    if (childPages.value.get(deviceId) !== requested) return
    const latest = new Map(childPages.value)
    const cur = latest.get(deviceId)
    if (cur) {
      latest.set(deviceId, { ...cur, loading: false, failed: true })
      childPages.value = latest
    }
  }
}

async function loadCurrentChannel() {
  const seq = ++sourceSeq
  channelError.value = undefined
  if (channel.value?.channelId !== props.cameraId) channel.value = null
  if (!props.cameraId) {
    channel.value = null
    return
  }
  try {
    const c = await getPreviewChannel(props.cameraId)
    if (seq !== sourceSeq) return
    channel.value = c
    emit('loaded', c)
  } catch (e) {
    if (seq === sourceSeq) channelError.value = e
  }
}

function defaultProfileId(c: PreviewChannel): string | null {
  const usable = c.profiles.filter((p) => p.enabled && p.configured)
  return (
    usable.find((p) => p.streamProfileId === c.defaultPreviewProfileId)?.streamProfileId ??
    usable[0]?.streamProfileId ??
    null
  )
}

function pickChannel(c: PreviewChannel) {
  popoverVisible.value = false
  emit('source', c, defaultProfileId(c))
}

interface ExpandableNode {
  expanded: boolean
  expand(): void
  collapse(): void
}

async function onNodeClick(data: PreviewCatalogNode, node: ExpandableNode) {
  if (data.kind === 'group') {
    const open = !node.expanded
    if (open) node.expand()
    else node.collapse()
    rememberExpand(data, open)
  } else if (data.kind === 'device') {
    if (data.device.channelCount === 1) {
      await loadDeviceChannels(data.device.deviceId)
      const entry = childPages.value.get(data.device.deviceId)
      if (!popoverVisible.value || !matchesQuery.value || !entry) return
      if (!entry.failed && entry.channels.length === 1) {
        pickChannel(entry.channels[0])
        return
      }
    }
    const open = !node.expanded
    if (open) {
      node.expand()
      if (!childPages.value.get(data.device.deviceId)?.failed)
        void loadDeviceChannels(data.device.deviceId)
    } else {
      node.collapse()
    }
    rememberExpand(data, open)
  } else if (data.kind === 'channel') {
    pickChannel(data.channel)
  } else if (data.kind === 'action' && !data.loading) {
    void loadDeviceChannels(data.deviceId, true)
  }
}

function onNodeExpand(data: PreviewCatalogNode) {
  rememberExpand(data, true)
  if (data.kind === 'device' && !synchronizingTree) {
    void loadDeviceChannels(data.device.deviceId)
  }
}

function onNodeCollapse(data: PreviewCatalogNode) {
  rememberExpand(data, false)
}

function rememberExpand(data: PreviewCatalogNode, open: boolean) {
  if (synchronizingTree || searching.value) return
  if (open) expandedKeys.add(data.key)
  else expandedKeys.delete(data.key)
}

function syncTreeExpansion() {
  void nextTick(() => {
    synchronizingTree = true
    const walk = (items: PreviewCatalogNode[]) => {
      for (const item of items) {
        if (!item.children.length) continue
        const node = treeRef.value?.getNode(item.key)
        if ((searching.value && item.kind === 'group') || expandedKeys.has(item.key)) {
          node?.expand()
        } else {
          node?.collapse()
        }
        walk(item.children)
      }
    }
    walk(treeNodes.value)
    synchronizingTree = false
  })
}

function togglePicker() {
  if (props.fixed) return
  popoverVisible.value = !popoverVisible.value
}

function openPicker() {
  if (props.fixed) return
  popoverVisible.value = true
}

function handleOutsideMouseDown(e: MouseEvent) {
  if (!popoverVisible.value) return
  const target = e.target as Node | null
  if (!target) return
  if (triggerRef.value?.contains(target) || popoverBodyRef.value?.contains(target)) return
  popoverVisible.value = false
}

function handleEscapeKey(e: KeyboardEvent) {
  if (popoverVisible.value && e.key === 'Escape') {
    popoverVisible.value = false
  }
}

watch([treeNodes, searching], syncTreeExpansion, { immediate: true })

watch(query, () => {
  ++deviceSeq
  loadingDevices.value = true
  directoryError.value = undefined
  globalThis.clearTimeout(searchTimer)
  searchTimer = globalThis.setTimeout(() => void loadDevices(false), 250)
})

watch(popoverVisible, (open) => {
  if (open && !matchesQuery.value && !directoryError.value && !loadingDevices.value) {
    void loadDevices(false)
  }
  if (open) {
    syncTreeExpansion()
    void nextTick(() => {
      const popper = (
        popoverRef.value as
          { popperRef?: { popperInstanceRef?: { update?: () => void } } } | undefined
      )?.popperRef?.popperInstanceRef
      popper?.update?.()
    })
  }
})

watch(() => props.cameraId, loadCurrentChannel)

onMounted(() => {
  document.addEventListener('mousedown', handleOutsideMouseDown)
  document.addEventListener('keydown', handleEscapeKey)
  void loadCurrentChannel()
})

onBeforeUnmount(() => {
  ++deviceSeq
  ++sourceSeq
  childPages.value.clear()
  globalThis.clearTimeout(searchTimer)
  document.removeEventListener('mousedown', handleOutsideMouseDown)
  document.removeEventListener('keydown', handleEscapeKey)
})

function focusProfile() {
  profileSelect.value?.focus()
}
defineExpose({ openPicker, focusProfile })
</script>

<template>
  <div class="source-picker" :class="{ 'source-picker--empty': !cameraId }">
    <div class="source-field source-field--channel">
      <span v-if="cameraId" class="source-field__label">相机画面</span>
      <button
        ref="triggerRef"
        type="button"
        class="channel-trigger"
        :class="{
          'is-open': popoverVisible,
          'is-disabled': fixed,
          'is-placeholder': cameraId && !displayBreadcrumb,
        }"
        :disabled="fixed"
        :title="
          fixed
            ? '任务发布后不能更换相机。如需更换，请新增任务。'
            : cameraId
              ? '切换相机'
              : '选择相机'
        "
        :aria-label="fixed ? displayBreadcrumb || '相机画面' : cameraId ? '切换相机' : '选择相机'"
        @mousedown.stop
        @click="togglePicker"
      >
        <ElIcon class="channel-trigger__icon"><VideoCamera /></ElIcon>
        <span class="channel-trigger__text">
          {{
            cameraId
              ? displayBreadcrumb || (channelError ? '暂时无法读取相机' : '正在读取相机…')
              : '选择相机'
          }}
        </span>
        <ElIcon v-if="fixed" class="channel-trigger__suffix"><Lock /></ElIcon>
        <ElIcon
          v-else-if="cameraId"
          class="channel-trigger__suffix channel-trigger__arrow"
          :class="{ 'is-rotated': popoverVisible }"
        >
          <ArrowDown />
        </ElIcon>
      </button>

      <ElPopover
        ref="popoverRef"
        :visible="popoverVisible"
        :virtual-ref="triggerRef"
        virtual-triggering
        :placement="cameraId ? 'bottom-start' : 'bottom'"
        width="min(440px, calc(100vw - 48px))"
        :offset="6"
        :teleported="true"
        popper-class="task-channel-tree-popover"
      >
        <div
          ref="popoverBodyRef"
          class="tree-popover"
          :class="{ 'tree-popover--initial': !cameraId }"
          @mousedown.stop
        >
          <div class="tree-popover__search">
            <ElInput v-model="query" :prefix-icon="Search" clearable placeholder="搜索相机名称" />
            <ElButton
              v-if="!directoryError"
              :icon="Refresh"
              :loading="loadingDevices"
              circle
              text
              aria-label="刷新设备目录"
              @click="loadDevices(false)"
            />
          </div>

          <div v-loading="loadingDevices && !treeNodes.length" class="tree-popover__body">
            <RequestError
              v-if="directoryError"
              :error="directoryError"
              action="加载相机列表"
              :advice="
                stale
                  ? failedAppend
                    ? '未能加载更多相机。'
                    : '未能更新，以下是上次加载的相机。'
                  : undefined
              "
              retry-label="重新加载"
              @retry="loadDevices(failedAppend)"
            />
            <ElTree
              v-if="treeNodes.length"
              ref="treeRef"
              class="channel-tree"
              :data="treeNodes"
              node-key="key"
              :props="{ label: 'label', children: 'children' }"
              :expand-on-click-node="false"
              empty-text="暂无可选相机"
              @node-click="onNodeClick"
              @node-expand="onNodeExpand"
              @node-collapse="onNodeCollapse"
            >
              <template #default="{ data }">
                <ElButton
                  v-if="data.kind === 'action'"
                  link
                  type="primary"
                  size="small"
                  :disabled="data.loading"
                  @click.stop="loadDeviceChannels(data.deviceId, true)"
                >
                  {{ data.label }}
                </ElButton>
                <div
                  v-else
                  class="tree-node"
                  :class="[
                    `tree-node--${data.kind}`,
                    {
                      'is-selected': data.kind === 'channel' && data.channel.channelId === cameraId,
                    },
                  ]"
                  :title="data.label"
                >
                  <ElIcon class="tree-node__icon">
                    <Folder v-if="data.kind === 'group'" />
                    <VideoCamera v-else-if="data.kind === 'device'" />
                    <VideoPlay v-else />
                  </ElIcon>
                  <span class="tree-node__label">{{ data.label }}</span>
                  <span
                    v-if="data.kind === 'device'"
                    class="tree-node__badge"
                    :class="{ 'is-single': data.device.channelCount === 1 }"
                    :title="
                      data.device.channelCount === 1 ? '单通道设备 · 点击直接选中' : undefined
                    "
                  >
                    {{
                      childPages.get(data.device.deviceId)?.loading
                        ? '加载中…'
                        : data.device.channelCount === 1
                          ? '1 路 · 点击选择'
                          : `${data.device.channelCount} 路`
                    }}
                  </span>
                  <ElIcon
                    v-if="data.kind === 'channel' && data.channel.channelId === cameraId"
                    class="tree-node__check"
                  >
                    <Check />
                  </ElIcon>
                </div>
              </template>
            </ElTree>

            <ElEmpty
              v-else-if="!directoryError && !loadingDevices && matchesQuery"
              :image-size="52"
              :description="searching ? '没找到“' + loadedQuery + '”' : '当前账号暂无可查看的相机'"
            >
              <ElButton v-if="searching" @click="query = ''">清空搜索</ElButton>
              <span v-else>请联系管理员确认相机授权。</span>
            </ElEmpty>
          </div>

          <div
            v-if="matchesQuery && !directoryError && !loadingDevices"
            class="tree-popover__footer"
          >
            <div class="tree-popover__counts">
              <span v-if="hasMoreDevices" class="sf-count-pill"
                >已加载 {{ devices.length }} 台</span
              >
              <span class="sf-count-pill">共 {{ deviceTotal }} 台</span>
            </div>
            <ElButton
              v-if="hasMoreDevices"
              link
              type="primary"
              size="small"
              :loading="loadingDevices"
              @click="loadDevices(true)"
            >
              加载更多
            </ElButton>
          </div>
        </div>
      </ElPopover>
    </div>

    <div v-if="cameraId" class="source-field source-field--profile">
      <span class="source-field__label">视频画质</span>
      <ElSelect
        ref="profileSelect"
        :model-value="
          selectedProfileOptions.some((p) => p.streamProfileId === profileId)
            ? profileId
            : undefined
        "
        :disabled="!channel"
        :placeholder="
          !channel ? '等待读取相机' : !defaultProfileId(channel) ? '暂无可用画质' : '请选择画质'
        "
        class="profile-select"
        @change="(p: string) => channel && emit('source', channel, p)"
      >
        <ElOption
          v-for="p in selectedProfileOptions"
          :key="p.streamProfileId"
          :disabled="!p.enabled || !p.configured"
          :value="p.streamProfileId"
          :label="formatProfileSummary(p)"
        />
      </ElSelect>
    </div>

    <RequestError
      v-if="channelError"
      class="source-error"
      :error="channelError"
      action="读取已选相机"
      @retry="loadCurrentChannel"
    />
  </div>
</template>

<style scoped>
.source-picker {
  display: grid;
  grid-template-columns: minmax(220px, 1.25fr) minmax(200px, 1fr);
  gap: 12px;
  align-items: center;
}

.source-picker.source-picker--empty {
  display: flex;
}
.source-picker--empty .channel-trigger {
  background: var(--sf-primary);
  color: white;
  border-color: var(--sf-primary);
  font-size: var(--sf-fs-body);
  height: 40px;
  padding: 0 18px;
}
.source-picker--empty .channel-trigger__icon {
  color: inherit;
}
.source-picker--empty .channel-trigger:hover:not(:disabled) {
  background: var(--sf-primary-hover);
}
.source-field {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.source-field__label {
  flex-shrink: 0;
  font-size: var(--sf-fs-sub);
  font-weight: 500;
  color: var(--sf-text-regular);
  white-space: nowrap;
}

.channel-trigger {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 0;
  height: 34px;
  padding: 0 11px;
  border: 1px solid var(--sf-border);
  border-radius: var(--sf-radius-sm);
  background: var(--sf-surface);
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-sub);
  text-align: left;
  cursor: pointer;
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}

.channel-trigger:hover:not(:disabled) {
  border-color: var(--sf-border-strong);
}

.channel-trigger.is-open {
  border-color: var(--sf-primary);
  box-shadow: 0 0 0 2px var(--sf-primary-soft);
}

.channel-trigger.is-disabled {
  background: var(--sf-surface-subtle);
  color: var(--sf-text-secondary);
  cursor: not-allowed;
}

.channel-trigger.is-placeholder .channel-trigger__text {
  color: var(--sf-text-muted);
}

.channel-trigger__icon {
  color: var(--sf-primary);
  flex-shrink: 0;
}

.channel-trigger__text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.channel-trigger__suffix {
  color: var(--sf-text-muted);
  flex-shrink: 0;
  transition: transform 0.18s ease;
}

.channel-trigger__arrow.is-rotated {
  transform: rotate(180deg);
}

.profile-select {
  flex: 1;
  min-width: 0;
}

.profile-select :deep(.el-select__wrapper) {
  min-height: 34px;
}

.source-error {
  grid-column: 1 / -1;
  margin: 0;
  font-size: var(--sf-fs-sub);
  color: var(--sf-danger);
}

.tree-popover {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.tree-popover--initial {
  max-height: clamp(168px, calc(50dvh - 72px), 430px);
  overflow: auto;
}
.tree-popover--initial .tree-popover__body {
  min-height: 72px;
}
.tree-popover__search {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tree-popover__body {
  max-height: min(340px, 45dvh);
  min-height: 150px;
  overflow: auto;
  padding-right: 4px;
}

.channel-tree {
  background: transparent;
  --el-tree-node-content-height: 34px;
  --el-tree-node-hover-bg-color: var(--sf-surface-subtle);
}

.channel-tree :deep(.el-tree-node__content) {
  border-radius: var(--sf-radius-sm);
  padding-right: 8px;
  margin-bottom: 2px;
}

.tree-node {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 0;
  padding: 2px 4px;
  border-radius: var(--sf-radius-sm);
}

.tree-node.is-selected {
  color: var(--sf-primary-active);
  font-weight: 600;
}

.tree-node--group .tree-node__label {
  font-weight: 600;
  color: var(--sf-text-primary);
}

.tree-node__icon {
  flex-shrink: 0;
  color: var(--sf-text-secondary);
}

.tree-node--device .tree-node__icon {
  color: var(--sf-primary);
}

.tree-node--channel .tree-node__icon {
  color: #0ea5e9;
}

.tree-node__label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--sf-fs-sub);
}

.tree-node__badge {
  flex-shrink: 0;
  padding: 1px 7px;
  border-radius: var(--sf-radius-pill);
  background: var(--sf-surface-muted);
  color: var(--sf-text-secondary);
  font-size: 12px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

.tree-node__badge.is-single {
  background: var(--sf-primary-soft);
  color: var(--sf-primary);
}

.tree-node__check {
  flex-shrink: 0;
  color: var(--sf-primary);
}

.tree-popover__footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--sf-border);
}

.tree-popover__counts {
  display: flex;
  align-items: center;
  gap: 6px;
}

@media (max-width: 720px) {
  .source-picker {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>

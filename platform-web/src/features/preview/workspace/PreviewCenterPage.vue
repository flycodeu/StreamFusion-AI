<!-- Live multi-stream preview workspace coordinating catalog sidebar, grid tiles, saved views, and diagnostics. -->
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElButton, ElEmpty, ElMessage } from 'element-plus'
import type { PreviewChannel } from '../api/types'
import RequestError from '../../../components/feedback/RequestError.vue'
import { defaultPlaybackProfile } from '../model'
import type { PreviewMenuAction } from '../model'
import type { PreviewFailure } from '../player/failure'
import {
  deviceLayout,
  getPreviewLayout,
  layoutCount,
  MAX_PREVIEW_SLOTS,
  type PreviewLayout,
} from './layouts'
import PreviewSlotMenu from './PreviewSlotMenu.vue'
import PreviewDiagnosticsDialog from './PreviewDiagnosticsDialog.vue'
import { usePreviewSlots } from './usePreviewSlots'
import { usePreviewCatalog } from '../catalog/usePreviewCatalog'
import { useSavedPreviewWorkspace } from './useSavedPreviewWorkspace'
import { sessionState } from '../../../session/state'
import { usePreviewContextMenu } from './model/usePreviewContextMenu'
import PreviewSidebar from './components/PreviewSidebar.vue'
import PreviewStageControls from './components/PreviewStageControls.vue'
import PreviewTile from './components/PreviewTile.vue'

defineOptions({ name: 'PreviewCenter' })
const route = useRoute(),
  router = useRouter()
const layout = ref<PreviewLayout>('4'),
  showStats = ref(false),
  catalogOpen = ref(false),
  maximizedSlot = ref<number | null>(null)
const selectedDevice = computed(() =>
  typeof route.query.deviceId === 'string' && /^[1-9][0-9]{0,18}$/.test(route.query.deviceId)
    ? route.query.deviceId
    : undefined,
)
const deviceMode = computed(() => route.query.mode === 'device')
const selectedChannel = computed(() =>
  deviceMode.value &&
  typeof route.query.channelId === 'string' &&
  /^[1-9][0-9]{0,18}$/.test(route.query.channelId)
    ? route.query.channelId
    : undefined,
)
const selectedProfile = computed(() =>
  selectedChannel.value &&
  typeof route.query.profileId === 'string' &&
  /^[1-9][0-9]{0,18}$/.test(route.query.profileId)
    ? route.query.profileId
    : undefined,
)
const activeSlot = ref(0)
let snapshotBusy = false
const diagnosticFailure = ref<PreviewFailure | null>(null)
const playback = usePreviewSlots()
const {
  slots,
  setVideoRef,
  assign,
  stop,
  switchProfile,
  sampleStats,
  snapshot,
  firstFrame,
  trim,
  muteAll,
  toggleAudio,
  clearIdentity,
} = playback
const {
  devices,
  channels,
  groups,
  childPages,
  loading,
  error,
  missingTrialChannel,
  search,
  searching,
  total,
  hasMore,
  loadedDeviceCount,
  deviceTitle,
  load,
  loadDeviceChannels,
  invalidate: invalidateCatalog,
  reset: resetCatalog,
  include: includeChannels,
} = usePreviewCatalog(
  () => ({
    deviceMode: deviceMode.value,
    deviceId: selectedDevice.value,
    trialChannelId: selectedChannel.value,
  }),
  async ({ channels: items, total: count, trialChannelId, isCurrent }) => {
    const single = trialChannelId
      ? items.find((channel) => channel.channelId === trialChannelId)
      : count === 1
        ? items[0]
        : undefined
    if (trialChannelId || single) {
      if (chooseLayout('1', isCurrent)) {
        if (single) {
          const profile = single.profiles.find(
            (p) => p.enabled && p.configured && p.streamProfileId === selectedProfile.value,
          )
          void assign(
            0,
            single,
            'MAIN',
            (profile ?? defaultPlaybackProfile(single))?.streamProfileId,
          )
        } else missingTrialChannel.value = true
      }
      return
    }
    const selectedLayout = deviceLayout(items.length)
    if (!chooseLayout(selectedLayout, isCurrent)) return
    for (let index = 0; index < Math.min(items.length, MAX_PREVIEW_SLOTS); index++)
      void assign(index, items[index]!, 'SUB')
    if (selectedLayout === '64')
      ElMessage.info(
        count > MAX_PREVIEW_SLOTS
          ? `已切换为8 × 8，展示前${MAX_PREVIEW_SLOTS}个通道`
          : `已切换为8 × 8，展示${items.length}个通道`,
      )
  },
)

const {
  context,
  contextSlot,
  contextChannels,
  contextProfiles,
  rememberFocus,
  restoreFocus,
  openContext,
  openMore,
  closeContext,
  dismissContext,
} = usePreviewContextMenu(
  slots,
  channels,
  activeSlot,
  catalogOpen,
  maximizedSlot,
  loadDeviceChannels,
)

const {
  openingView,
  retryingSlots,
  currentView,
  openView,
  retrySlot,
  cancel: cancelSavedView,
} = useSavedPreviewWorkspace(layout, playback, {
  takeWorkspace() {
    // An explicit saved workspace supersedes the automatic device entry.
    invalidateCatalog()
    closeContext()
  },
  chooseLayout(value, isCurrent) {
    if (!chooseLayout(value, isCurrent)) return false
    maximizedSlot.value = null
    activeSlot.value = 0
    return true
  },
  showRestoredChannels: includeChannels,
})

const slotCount = computed(() => layoutCount(layout.value))
const workspaceOccupied = computed(() => slots.some((slot) => slot.channel || slot.player))
const layoutDefinition = computed(() => getPreviewLayout(layout.value))
const gridStyle = computed(() => ({
  '--layout-columns': layoutDefinition.value.columns,
  '--layout-rows': layoutDefinition.value.rows,
  '--layout-lead-span': layoutDefinition.value.leadSpan || 1,
  '--layout-min-height': `${Math.max(320, layoutDefinition.value.rows * 72)}px`,
  '--layout-narrow-width':
    layoutDefinition.value.columns >= 3
      ? `${Math.max(480, layoutDefinition.value.columns * 104)}px`
      : '0px',
  '--layout-narrow-height': `${Math.max(440, layoutDefinition.value.rows * 84)}px`,
}))

const pendingAssignments = new Set<number>()
let statsTimer: ReturnType<typeof globalThis.setInterval> | undefined

function addChannel(channel: PreviewChannel) {
  if (openingView.value) return
  const existing = slots.findIndex(
    (slot, index) => index < slotCount.value && slot.channel?.channelId === channel.channelId,
  )
  if (existing >= 0) {
    activeSlot.value = existing
    catalogOpen.value = false
    return
  }
  const empty =
    !slots[activeSlot.value]?.channel && !pendingAssignments.has(activeSlot.value)
      ? activeSlot.value
      : slots.findIndex(
          (slot, index) =>
            index < slotCount.value && !slot.channel && !pendingAssignments.has(index),
        )
  const index = empty >= 0 ? empty : activeSlot.value
  activeSlot.value = index
  pendingAssignments.add(index)
  catalogOpen.value = false
  void assign(index, channel, deviceMode.value ? 'SUB' : 'MAIN').finally(() =>
    pendingAssignments.delete(index),
  )
}

function chooseLayout(value: PreviewLayout, isCurrent = () => true): boolean {
  closeContext()
  if (!isCurrent()) return false
  trim(value)
  layout.value = value
  const count = layoutCount(value)
  activeSlot.value = Math.min(activeSlot.value, count - 1)
  if (maximizedSlot.value !== null && maximizedSlot.value >= count) maximizedSlot.value = null
  return true
}

function tileKeydown(event: globalThis.KeyboardEvent, index: number) {
  if (event.target !== event.currentTarget) return
  if (event.key === 'ContextMenu' || (event.key === 'F10' && event.shiftKey)) {
    event.preventDefault()
    openMore(event, index)
  } else if (event.key === 'Enter') {
    event.preventDefault()
    activeSlot.value = index
    toggleMaximize(index)
  }
}

function toggleMaximize(index: number) {
  if (!slots[index]?.channel) return
  maximizedSlot.value = maximizedSlot.value === index ? null : index
}

function closeSlot(index: number) {
  if (openingView.value) return
  if (maximizedSlot.value === index) maximizedSlot.value = null
  void stop(index)
}

function showDiagnostics(index: number, event?: globalThis.MouseEvent) {
  const failure = slots[index].error
  if (!failure) return
  if (event) rememberFocus(event.currentTarget)
  diagnosticFailure.value = { ...failure }
}

function closeDiagnostics() {
  diagnosticFailure.value = null
  restoreFocus()
}

async function menuAction(action: PreviewMenuAction) {
  if (openingView.value) return
  const index = context.value?.slot
  if (index == null) return
  closeContext(action !== 'diagnostics')
  if (action === 'diagnostics') showDiagnostics(index)
  if (action === 'snapshot') {
    if (snapshotBusy) return
    snapshotBusy = true
    try {
      if (!(await snapshot(index))) ElMessage.info('当前还没有可抓取的画面')
    } catch {
      ElMessage.error('截图生成失败，请重试')
    } finally {
      snapshotBusy = false
    }
  }
  if (action === 'maximize') toggleMaximize(index)
  if (action === 'reconnect') void retrySlot(index)
  if (action === 'close') closeSlot(index)
}

function menuChannel(cameraId: string) {
  if (openingView.value) return
  const index = context.value?.slot,
    channel = channels.value.find((item) => item.channelId === cameraId)
  closeContext()
  if (index != null && channel) void assign(index, channel, slots[index].usage)
}

function menuProfile(profileId: string) {
  if (openingView.value) return
  const index = context.value?.slot
  closeContext()
  if (index != null) void switchProfile(index, profileId)
}

watch([deviceMode, selectedDevice, selectedChannel, selectedProfile], () => {
  cancelSavedView()
  resetCatalog()
  muteAll()
  slots.forEach((_slot, index) => stop(index))
  layout.value = deviceMode.value ? '1' : '4'
  maximizedSlot.value = null
  void load()
})

watch(
  [() => sessionState.me?.user.id, () => sessionState.epoch],
  () => {
    cancelSavedView()
    resetCatalog()
    muteAll()
    closeContext(false)
    diagnosticFailure.value = null
    void clearIdentity()
  },
  { flush: 'sync' },
)

watch(showStats, (visible) => {
  if (visible) void sampleStats()
})

onMounted(() => {
  void load()
  statsTimer = globalThis.setInterval(() => {
    if (showStats.value) void sampleStats()
  }, 5000)
  globalThis.document.addEventListener('keydown', dismissContext)
})

onBeforeUnmount(() => {
  muteAll()
  globalThis.clearInterval(statsTimer)
  globalThis.document.removeEventListener('keydown', dismissContext)
})
</script>

<template>
  <div class="preview-page" :class="{ 'device-preview': deviceMode }">
    <button
      v-if="catalogOpen && !deviceMode"
      class="catalog-backdrop"
      type="button"
      aria-label="关闭相机列表"
      @click="catalogOpen = false"
    />
    <PreviewSidebar
      v-if="!deviceMode"
      v-model:search="search"
      :open="catalogOpen"
      :loading="loading"
      :devices="devices"
      :child-pages="childPages"
      :groups="groups"
      :searching="searching"
      :has-more="hasMore"
      :loaded-device-count="loadedDeviceCount"
      :total="total"
      @refresh="load()"
      @load-more="load(true)"
      @expand-device="loadDeviceChannels"
      @more-channels="loadDeviceChannels($event, true)"
      @channel="addChannel"
    />
    <main class="preview-stage">
      <header v-if="deviceMode" class="stage-toolbar">
        <div>
          <ElButton size="small" @click="router.back()">返回</ElButton>
          <h2>{{ deviceMode ? deviceTitle : '预览中心' }}</h2>
        </div>
      </header>
      <RequestError :error="error" />
      <div
        v-if="
          deviceMode && !loading && (missingTrialChannel || !channels.length) && !workspaceOccupied
        "
        class="device-empty"
      >
        <ElEmpty
          :description="
            missingTrialChannel ? '找不到要试播的通道，请返回相机列表确认' : '暂无可见通道'
          "
        />
      </div>
      <div v-else class="preview-canvas">
        <div
          class="preview-grid"
          :class="{
            [`layout-${layout}`]: true,
            dense: layoutDefinition.columns >= 5,
          }"
          :style="gridStyle"
        >
          <PreviewTile
            v-for="(slot, index) in slots.slice(0, slotCount)"
            :key="index"
            :slot-data="slot"
            :index="index"
            :selected="activeSlot === index"
            :maximized="maximizedSlot === index"
            :lead="Boolean(layoutDefinition.leadSpan) && index === 0"
            :dense="layoutDefinition.columns >= 5"
            :show-stats="showStats"
            :opening-view="openingView"
            :retrying="retryingSlots.has(index)"
            :menu-open="context?.slot === index"
            @select="activeSlot = index"
            @keydown="tileKeydown($event, index)"
            @contextmenu="openContext($event, index)"
            @toggle-maximize="toggleMaximize(index)"
            @video-ref="setVideoRef(index, $event)"
            @first-frame="firstFrame(index)"
            @trial-play="
              slot.channel &&
              assign(
                index,
                slot.channel,
                'MAIN',
                defaultPlaybackProfile(slot.channel)?.streamProfileId,
              )
            "
            @retry="retrySlot(index)"
            @show-diagnostics="showDiagnostics(index, $event)"
            @toggle-audio="toggleAudio(index)"
            @open-more="openMore($event, index)"
            @close-slot="closeSlot(index)"
          />
        </div>
      </div>
      <PreviewStageControls
        :device-mode="deviceMode"
        :catalog-open="catalogOpen"
        :show-stats="showStats"
        :opening-view="openingView"
        :layout="layout"
        :current-view="currentView"
        @toggle-catalog="catalogOpen = !catalogOpen"
        @toggle-stats="showStats = !showStats"
        @open-view="openView"
        @select-layout="(value) => !openingView && chooseLayout(value)"
      />
    </main>
    <PreviewSlotMenu
      v-if="context && contextSlot?.channel"
      :position="context"
      :channels="contextChannels"
      :profiles="contextProfiles"
      :camera-id="contextSlot.channel.channelId"
      :profile-id="contextSlot.profile?.streamProfileId"
      :playing="contextSlot.state === 'PLAYING'"
      :failed="Boolean(contextSlot.error)"
      @close="closeContext"
      @action="menuAction"
      @channel="menuChannel"
      @profile="menuProfile"
    />
    <PreviewDiagnosticsDialog
      v-if="diagnosticFailure"
      :failure="diagnosticFailure"
      @close="closeDiagnostics"
    />
  </div>
</template>

<style scoped src="./styles/preview-shell.css" />

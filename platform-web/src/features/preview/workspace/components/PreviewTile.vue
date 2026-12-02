<!-- Single live-preview tile rendering WebRTC video, overlays, error recovery, and controls. -->
<script setup lang="ts">
import { Close, Headset, MoreFilled, MuteNotification, VideoPlay } from '@element-plus/icons-vue'
import { ElButton } from 'element-plus'
import type { PreviewStats } from '../../api/types'
import { defaultPlaybackProfile, usageLabels } from '../../model'
import type { PreviewSlot } from '../usePreviewSlots'

const props = defineProps<{
  slotData: PreviewSlot
  index: number
  selected: boolean
  maximized: boolean
  lead: boolean
  dense: boolean
  showStats: boolean
  openingView: boolean
  retrying: boolean
  menuOpen: boolean
}>()

const emit = defineEmits<{
  select: []
  keydown: [event: globalThis.KeyboardEvent]
  contextmenu: [event: globalThis.MouseEvent]
  toggleMaximize: []
  videoRef: [element: unknown]
  firstFrame: []
  trialPlay: []
  retry: []
  showDiagnostics: [event: globalThis.MouseEvent]
  toggleAudio: []
  openMore: [event: globalThis.MouseEvent | globalThis.KeyboardEvent]
  closeSlot: []
}>()

function soundTitle() {
  if (props.slotData.audio === 'BLOCKED') return '浏览器阻止发声，点击重试'
  if (props.slotData.audio !== 'AVAILABLE') return '尚未收到可播放音轨'
  return props.slotData.muted ? '打开声音（本页仅一路有声）' : '静音'
}

function displayRate(stats: PreviewStats | null) {
  return stats?.mediaKbps == null ? '码率待采集' : `${stats.mediaKbps.toFixed(0)} kbps`
}

function rateDetails(stats: PreviewStats | null) {
  return [
    stats?.videoCodec,
    stats?.width && stats.height ? `${stats.width} × ${stats.height}` : null,
    stats?.frameRate ? `${stats.frameRate} fps` : null,
  ]
    .filter(Boolean)
    .join(' · ')
}
</script>

<template>
  <article
    class="preview-tile"
    :class="{
      occupied: Boolean(slotData.channel || slotData.player),
      playing: slotData.state === 'PLAYING',
      selected,
      maximized,
      lead,
      dense,
    }"
    tabindex="0"
    aria-keyshortcuts="Shift+F10"
    :aria-label="
      slotData.channel
        ? `${slotData.channel.name}，${usageLabels[slotData.profile?.usage || slotData.usage]}`
        : `画面 ${index + 1}`
    "
    @click="emit('select')"
    @focusin="emit('select')"
    @keydown="emit('keydown', $event)"
    @contextmenu="emit('contextmenu', $event)"
    @dblclick="emit('toggleMaximize')"
  >
    <video
      v-if="slotData.channel"
      :ref="(element) => emit('videoRef', element)"
      autoplay
      :muted="slotData.muted"
      playsinline
      @playing="emit('firstFrame')"
    />
    <div v-if="slotData.channel" class="tile-overlays">
      <div class="tile-caption" aria-hidden="true">
        <span class="tile-name" :title="slotData.channel.name">{{ slotData.channel.name }}</span>
        <span class="tile-usage">{{ usageLabels[slotData.profile?.usage || slotData.usage] }}</span>
      </div>
      <div v-if="showStats" class="tile-stats" title="媒体服务观测速率">
        <span>{{ displayRate(slotData.stats) }}</span>
        <span v-if="rateDetails(slotData.stats)" :title="rateDetails(slotData.stats)">{{
          rateDetails(slotData.stats)
        }}</span>
      </div>
    </div>
    <div
      v-if="(slotData.channel || slotData.player) && slotData.state !== 'PLAYING'"
      class="tile-state"
    >
      <VideoPlay v-if="slotData.state !== 'ERROR'" class="state-icon" /><span>{{
        slotData.error?.message || '正在连接…'
      }}</span>
      <div v-if="slotData.state === 'ERROR'" class="tile-error-actions">
        <ElButton
          v-if="
            slotData.channel &&
            !slotData.profile &&
            !slotData.savedProfileId &&
            defaultPlaybackProfile(slotData.channel)
          "
          size="small"
          text
          type="primary"
          :disabled="openingView"
          @click.stop="emit('trialPlay')"
          @dblclick.stop
          >用可用码流试播</ElButton
        >
        <ElButton
          v-if="slotData.profile || slotData.savedProfileId"
          size="small"
          text
          type="primary"
          :disabled="openingView || retrying"
          :loading="retrying"
          @click.stop="emit('retry')"
          @dblclick.stop
          >{{ slotData.savedProfileId ? '重新检查' : '重连' }}</ElButton
        >
        <span
          v-else-if="!slotData.channel || !defaultPlaybackProfile(slotData.channel)"
          class="tile-reselect"
        >
          请从相机列表重新选择，或重试打开收藏
        </span>
        <ElButton
          v-if="slotData.error"
          size="small"
          text
          @click.stop="emit('showDiagnostics', $event)"
          @dblclick.stop
          >排查信息</ElButton
        >
      </div>
    </div>
    <div v-if="!slotData.channel && !slotData.player" class="tile-empty">
      <VideoPlay /><span>{{ index + 1 }}</span>
    </div>
    <button
      v-if="slotData.channel"
      class="tile-audio"
      type="button"
      :aria-label="soundTitle()"
      :title="soundTitle()"
      :aria-pressed="!slotData.muted"
      :disabled="openingView || slotData.state !== 'PLAYING' || slotData.audio === 'UNKNOWN'"
      @click.stop="emit('toggleAudio')"
      @dblclick.stop
    >
      <MuteNotification v-if="slotData.muted" /><Headset v-else />
    </button>
    <button
      v-if="slotData.channel && maximized"
      class="tile-fullscreen-exit"
      type="button"
      aria-label="退出大屏"
      @click.stop="emit('toggleMaximize')"
      @dblclick.stop
    >
      退出大屏
    </button>
    <button
      v-if="slotData.channel"
      class="tile-more"
      type="button"
      :aria-label="`${slotData.channel.name} 更多操作`"
      aria-haspopup="dialog"
      aria-controls="preview-slot-menu"
      :aria-expanded="menuOpen"
      @click.stop="emit('openMore', $event)"
      @dblclick.stop
    >
      <MoreFilled />
    </button>
    <button
      v-if="slotData.channel || slotData.player"
      class="tile-close"
      type="button"
      aria-label="关闭画面"
      :disabled="openingView"
      @click.stop="emit('closeSlot')"
      @dblclick.stop
    >
      <Close />
    </button>
  </article>
</template>

<style scoped src="../styles/preview-tile.css" />

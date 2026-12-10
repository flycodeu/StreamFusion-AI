<script setup lang="ts">
/* global document, HTMLElement, HTMLVideoElement, RTCPeerConnection, window */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton, ElDialog, ElTag } from 'element-plus'
import { FullScreen, Refresh } from '@element-plus/icons-vue'
import { request } from '../../../api/client'
import { object, string } from '../../../api/parse'
import RequestError from '../../../components/feedback/RequestError.vue'
import { gatherIce } from '../../preview/player/player'
import type { Task } from './model'

const props = defineProps<{ task: Task }>()
const emit = defineEmits<{ close: [] }>()
const stage = ref<HTMLElement>()
const video = ref<HTMLVideoElement>()
const ready = ref(false)
const connecting = ref(false)
const resolution = ref('')
const isFullscreen = ref(false)
const error = ref<unknown>()
let viewer:
  { path: string; peer: RTCPeerConnection; timer?: number; firstFrame?: number } | undefined

const canFullscreen = computed(
  () => typeof document !== 'undefined' && Boolean(document.fullscreenEnabled),
)

function syncResolution() {
  const el = video.value
  if (el && el.videoWidth > 0 && el.videoHeight > 0) {
    resolution.value = `${el.videoWidth}×${el.videoHeight}`
  }
}

function handlePlaying() {
  ready.value = true
  connecting.value = false
  syncResolution()
}

function handleFullscreenChange() {
  isFullscreen.value = Boolean(stage.value && document.fullscreenElement === stage.value)
}

async function toggleFullscreen() {
  const el = stage.value
  if (!el) return
  try {
    if (document.fullscreenElement === el) {
      await document.exitFullscreen()
    } else if (typeof el.requestFullscreen === 'function') {
      await el.requestFullscreen()
    }
  } catch {
    // Ignore browser fullscreen permission/gesture rejections.
  }
}

function disconnect(current = viewer) {
  if (!current || viewer !== current) return
  viewer = undefined
  ready.value = false
  connecting.value = false
  resolution.value = ''
  globalThis.clearTimeout(current.timer)
  globalThis.clearTimeout(current.firstFrame)
  current.peer.ontrack = null
  current.peer.onconnectionstatechange = null
  current.peer.close()
  if (video.value) video.value.srcObject = null
  void release(current.path)
}

async function release(path: string) {
  await request({ path, method: 'DELETE', successStatus: 200, decode: () => undefined }).catch(
    () => {},
  )
}

function renew(current: NonNullable<typeof viewer>) {
  current.timer = window.setTimeout(async () => {
    if (viewer !== current) return
    try {
      await request({
        path: current.path,
        method: 'PUT',
        successStatus: 200,
        decode: () => undefined,
      })
      if (viewer === current) renew(current)
    } catch (cause) {
      if (viewer === current) {
        error.value = cause
        disconnect()
      }
    }
  }, 8000)
}

async function play() {
  disconnect()
  error.value = undefined
  connecting.value = true
  if (typeof globalThis.RTCPeerConnection !== 'function') {
    connecting.value = false
    error.value = new Error('当前浏览器不支持实时预览')
    return
  }
  if (typeof globalThis.crypto?.randomUUID !== 'function') {
    connecting.value = false
    error.value = new Error('请通过 HTTPS 或本机地址打开平台后重试')
    return
  }
  const path = '/algorithm/tasks/' + props.task.id + '/preview/' + globalThis.crypto.randomUUID()
  const peer = new globalThis.RTCPeerConnection()
  const current: NonNullable<typeof viewer> = { peer, path }
  viewer = current
  try {
    peer.addTransceiver('video', { direction: 'recvonly' })
    peer.ontrack = (event) => {
      if (viewer !== current || !video.value) return
      video.value.srcObject = event.streams[0] ?? new globalThis.MediaStream([event.track])
      void video.value.play().catch(() => {})
    }
    peer.onconnectionstatechange = () => {
      if (viewer !== current || peer.connectionState !== 'failed') return
      error.value = new Error('无法与算法节点建立媒体连接，请核对节点 ZLM 的 WebRTC 网络配置')
      disconnect()
    }
    await peer.setLocalDescription(await peer.createOffer())
    await gatherIce(peer)
    if (viewer !== current) return
    const answer = await request({
      path,
      method: 'POST',
      body: { sdp: peer.localDescription?.sdp },
      timeoutMs: 25000,
      successStatus: 200,
      decode: (value) => string(object(value).sdp),
    })
    if (viewer !== current) {
      void release(path)
      return
    }
    await peer.setRemoteDescription({ type: 'answer', sdp: answer.data })
    if (viewer === current) {
      current.firstFrame = window.setTimeout(() => {
        if (viewer !== current || ready.value) return
        error.value = new Error('未收到检测画面，请确认节点 ZLM 的 WebRTC 地址和端口可达')
        disconnect()
      }, 12000)
      renew(current)
    }
  } catch (cause) {
    if (viewer !== current) return
    error.value = cause
    disconnect()
  }
}

onMounted(() => {
  document.addEventListener('fullscreenchange', handleFullscreenChange)
  void play()
})
onBeforeUnmount(() => {
  document.removeEventListener('fullscreenchange', handleFullscreenChange)
  if (stage.value && document.fullscreenElement === stage.value) {
    void document.exitFullscreen().catch(() => {})
  }
  disconnect()
})
</script>

<template>
  <ElDialog
    :model-value="true"
    width="min(1280px, 94vw)"
    top="3vh"
    append-to-body
    class="task-live-dialog"
    @update:model-value="(value) => !value && emit('close')"
  >
    <template #header>
      <div class="task-live-header">
        <div class="task-live-header__title">
          <span class="task-live-header__name">{{ task.name }}</span>
          <ElTag size="small" type="danger" effect="plain">检测预览</ElTag>
          <span v-if="resolution" class="task-live-header__meta sf-mono">{{ resolution }}</span>
        </div>
        <div class="task-live-header__actions">
          <ElButton
            v-if="canFullscreen"
            size="small"
            :icon="FullScreen"
            :disabled="!ready"
            @click="toggleFullscreen"
          >
            {{ isFullscreen ? '退出全屏' : '全屏' }}
          </ElButton>
          <ElButton size="small" :icon="Refresh" :loading="connecting" @click="play">
            重连
          </ElButton>
        </div>
      </div>
    </template>

    <RequestError v-if="error" :error="error" />
    <div ref="stage" class="task-live-video">
      <video
        ref="video"
        playsinline
        autoplay
        muted
        @loadedmetadata="syncResolution"
        @resize="syncResolution"
        @playing="handlePlaying"
      />
      <span v-if="!ready && !error" role="status">正在连接检测画面</span>
    </div>
    <template #footer>
      <ElButton v-if="error" @click="play">重试</ElButton>
      <ElButton @click="emit('close')">关闭</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.task-live-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding-right: 28px;
}
.task-live-header__title,
.task-live-header__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.task-live-header__name {
  font-size: 15px;
  font-weight: 600;
  color: var(--sf-text-primary);
}
.task-live-header__meta {
  font-size: 12px;
  color: var(--sf-text-secondary);
}
.task-live-video {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  aspect-ratio: 16 / 9;
  max-height: 78vh;
  background: #0f172a;
  color: white;
  border-radius: 4px;
  overflow: hidden;
}
.task-live-video:fullscreen {
  width: 100vw;
  height: 100vh;
  max-height: none;
  border-radius: 0;
}
.task-live-video video {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}
.task-live-video span {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  pointer-events: none;
}
</style>

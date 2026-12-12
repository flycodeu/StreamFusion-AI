<script setup lang="ts">
/* global document, HTMLElement, HTMLVideoElement, RTCPeerConnection, window */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton, ElDialog, ElTag } from 'element-plus'
import { FullScreen, Refresh } from '@element-plus/icons-vue'
import { ApiRequestError } from '../../../lib/http/error'
import { request } from '../../../api/client'
import { object, string } from '../../../api/parse'
import RequestError from '../../../components/feedback/RequestError.vue'
import { gatherIce } from '../../preview/player/player'
import type { Task } from './model'

const props = defineProps<{ task: Task; canViewOriginal?: boolean }>()
const emit = defineEmits<{ close: []; original: [task: Task] }>()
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
  if (!viewer || error.value) return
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
    error.value = new ApiRequestError('CLIENT_FEEDBACK', '当前浏览器不支持实时预览，请更换浏览器。')
    return
  }
  if (typeof globalThis.crypto?.randomUUID !== 'function') {
    connecting.value = false
    error.value = new ApiRequestError(
      'CLIENT_FEEDBACK',
      '当前访问方式不支持实时预览，请联系管理员获取安全访问地址。',
    )
    return
  }
  const path = '/algorithm/tasks/' + props.task.id + '/preview/' + globalThis.crypto.randomUUID()
  let peer: RTCPeerConnection
  try {
    peer = new globalThis.RTCPeerConnection()
  } catch {
    connecting.value = false
    error.value = new ApiRequestError('CLIENT_FEEDBACK', '浏览器无法打开检测画面，请更换浏览器。')
    return
  }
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
      error.value = new ApiRequestError('CLIENT_FEEDBACK', '检测画面连接中断。')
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
        error.value = new ApiRequestError('CLIENT_FEEDBACK', '暂时看不到带检测框的画面。')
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
          <span class="task-live-header__name">{{ task.name }} · {{ task.cameraName }}</span>
          <ElTag size="small" type="primary" effect="plain">检测预览</ElTag>
          <span v-if="resolution" class="task-live-header__meta sf-mono">{{ resolution }}</span>
        </div>
        <div v-if="ready" class="task-live-header__actions">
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
            重新连接
          </ElButton>
        </div>
      </div>
    </template>

    <div ref="stage" class="task-live-video" :class="{ 'has-error': !!error }">
      <video
        ref="video"
        playsinline
        autoplay
        muted
        @loadedmetadata="syncResolution"
        @resize="syncResolution"
        @playing="handlePlaying"
      />
      <div v-if="error" class="live-feedback">
        <RequestError :error="error" action="查看带检测框的画面" />
        <div class="live-feedback__actions">
          <ElButton type="primary" :icon="Refresh" @click="play">重新连接</ElButton>
          <ElButton v-if="canViewOriginal" @click="emit('original', task)">看原始画面</ElButton>
        </div>
        <p v-if="canViewOriginal">原始画面不带检测框。</p>
      </div>
      <span v-else-if="!ready" role="status">正在连接检测画面</span>
    </div>
    <template #footer>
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
  min-width: 0;
  overflow-wrap: anywhere;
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
  max-height: calc(94dvh - 146px);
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
.live-feedback {
  position: absolute;
  max-width: min(90%, 460px);
  max-height: 90%;
  overflow: auto;
  background: var(--sf-surface);
  border-radius: var(--sf-radius-md);
  color: var(--sf-text-primary);
  padding: 20px 24px;
  text-align: center;
}
.live-feedback :deep(.request-error) {
  color: var(--sf-text-primary);
  font-size: var(--sf-fs-body);
  margin: 0 0 16px;
}
.live-feedback p {
  font-size: var(--sf-fs-sub);
  margin: 12px 0 0;
}
.live-feedback__actions {
  display: flex;
  gap: 10px;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
}
.live-feedback__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
@media (max-width: 600px) {
  .task-live-video.has-error {
    min-height: min(240px, 58dvh);
  }
  .live-feedback {
    width: calc(100% - 20px);
    max-width: unset;
    padding: 14px;
    box-sizing: border-box;
  }
  .live-feedback__actions :deep(.el-button) {
    padding-inline: 10px;
  }
}
.task-live-video > span {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  pointer-events: none;
}
</style>

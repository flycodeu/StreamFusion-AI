<script setup lang="ts">
/* global HTMLVideoElement, RTCPeerConnection, window */
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton, ElDialog } from 'element-plus'
import { request } from '../../../api/client'
import { object, string } from '../../../api/parse'
import RequestError from '../../../components/feedback/RequestError.vue'
import { gatherIce } from '../../preview/player/player'
import type { Task } from './model'

const props = defineProps<{ task: Task }>()
const emit = defineEmits<{ close: [] }>()
const video = ref<HTMLVideoElement>()
const ready = ref(false)
const error = ref<unknown>()
let viewer:
  { path: string; peer: RTCPeerConnection; timer?: number; firstFrame?: number } | undefined

function disconnect(current = viewer) {
  if (!current || viewer !== current) return
  viewer = undefined
  ready.value = false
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
  if (typeof globalThis.RTCPeerConnection !== 'function') {
    error.value = new Error('当前浏览器不支持实时预览')
    return
  }
  if (typeof globalThis.crypto?.randomUUID !== 'function') {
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

onMounted(play)
onBeforeUnmount(() => disconnect())
</script>

<template>
  <ElDialog
    :model-value="true"
    :title="task.name + ' · 带框预览'"
    width="min(920px, 96vw)"
    append-to-body
    @update:model-value="(value) => !value && emit('close')"
  >
    <RequestError v-if="error" :error="error" />
    <div class="task-live-video">
      <video ref="video" playsinline autoplay muted @playing="ready = true" />
      <span v-if="!ready && !error" role="status">正在连接检测画面</span>
    </div>
    <template #footer>
      <ElButton v-if="error" @click="play">重试</ElButton>
      <ElButton @click="emit('close')">关闭</ElButton>
    </template>
  </ElDialog>
</template>

<style scoped>
.task-live-video {
  position: relative;
  background: #10151d;
  color: white;
  border-radius: var(--sf-radius-md);
  overflow: hidden;
}
.task-live-video video {
  display: block;
  width: 100%;
  aspect-ratio: 16 / 9;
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

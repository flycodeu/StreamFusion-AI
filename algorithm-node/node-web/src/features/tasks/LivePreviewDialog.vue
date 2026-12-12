<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ElAlert, ElButton, ElDialog, ElRadioButton, ElRadioGroup, ElTag } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import { ApiError, errorText, requestJson } from '../../api/client'
import ErrorDetails from '../../components/ErrorDetails.vue'
import { sessionState } from '../../session/state'

export interface LivePreviewTarget {
  taskId: string
  name: string
  runId: string
  origin: 'LOCAL' | 'PLATFORM'
  previewMode?: string
  previewRawEnabled?: boolean
}

interface PreviewLeaseResponse {
  runId: string
  viewerId: string
  mode: string
  rawEnabled: boolean
  activeViewers: number
  expiresAt: string
}

interface WebRtcAnswerResponse {
  type: 'answer'
  sdp: string
}

const props = defineProps<{
  visible: boolean
  target: LivePreviewTarget | null
}>()

const emit = defineEmits<{
  'update:visible': [value: boolean]
}>()

const videoRef = ref<{
  srcObject: unknown
  videoWidth: number
  videoHeight: number
  play: () => Promise<void>
} | null>(null)

const kind = ref<'annotated' | 'raw'>('annotated')
const viewerId = ref<string | null>(null)
const leaseMode = ref<string>('ON_DEMAND')
const rawEnabled = ref(false)
const activeViewers = ref<number | null>(null)
const connecting = ref(false)
const playing = ref(false)
const resolutionText = ref('')
const errorMsg = ref('')
const noticeMsg = ref('')
const previewError = shallowRef<unknown>(null)

let renewTimer: number | null = null
let activeRunId: string | null = null
let activePeer: InstanceType<typeof globalThis.RTCPeerConnection> | null = null
let connectSeq = 0

const isAdmin = computed(() => Boolean(sessionState.user?.isSuperuser))
const canViewRaw = computed(() => isAdmin.value && rawEnabled.value)

function clearRenewTimer(): void {
  if (renewTimer !== null) {
    window.clearInterval(renewTimer)
    renewTimer = null
  }
}

function closePeer(): void {
  if (activePeer) {
    try {
      activePeer.ontrack = null
      activePeer.onconnectionstatechange = null
      activePeer.close()
    } catch {
      // ignore cleanup failures
    }
    activePeer = null
  }
  if (videoRef.value) {
    videoRef.value.srcObject = null
  }
  playing.value = false
  resolutionText.value = ''
}

async function releaseLease(): Promise<void> {
  const rid = activeRunId
  const vid = viewerId.value
  activeRunId = null
  viewerId.value = null
  clearRenewTimer()
  closePeer()
  if (!rid || !vid) return
  try {
    await requestJson(
      `/node/api/runs/${encodeURIComponent(rid)}/preview/lease/${encodeURIComponent(vid)}/`,
      { method: 'DELETE' },
    )
  } catch {
    // Server TTL cleans up lease if close races with shutdown.
  }
}

function waitIceGathering(
  peer: InstanceType<typeof globalThis.RTCPeerConnection>,
  timeoutMs = 1500,
): Promise<void> {
  if (peer.iceGatheringState === 'complete') return Promise.resolve()
  return new Promise((resolve) => {
    const timer = window.setTimeout(() => {
      peer.removeEventListener('icegatheringstatechange', onState)
      resolve()
    }, timeoutMs)
    function onState(): void {
      if (peer.iceGatheringState === 'complete') {
        window.clearTimeout(timer)
        peer.removeEventListener('icegatheringstatechange', onState)
        resolve()
      }
    }
    peer.addEventListener('icegatheringstatechange', onState)
  })
}

async function negotiateWebRtc(runId: string, seq: number): Promise<void> {
  closePeer()
  const PeerCtor = globalThis.RTCPeerConnection
  const StreamCtor = globalThis.MediaStream
  if (typeof PeerCtor !== 'function' || typeof StreamCtor !== 'function') {
    throw new ApiError(0, 'PLAYBACK_UNSUPPORTED', '当前浏览器不支持预览')
  }

  const peer = new PeerCtor()
  activePeer = peer
  peer.addTransceiver('video', { direction: 'recvonly' })
  const stream = new StreamCtor()

  peer.ontrack = (ev) => {
    if (connectSeq !== seq || activePeer !== peer) return
    if (!stream.getTracks().some((t) => t.id === ev.track.id)) {
      stream.addTrack(ev.track)
    }
    if (videoRef.value) {
      videoRef.value.srcObject = stream
      void videoRef.value.play().catch(() => {})
    }
  }

  peer.onconnectionstatechange = () => {
    if (connectSeq !== seq || activePeer !== peer) return
    const st = peer.connectionState
    if (st === 'connected') {
      playing.value = true
      errorMsg.value = ''
    } else if (st === 'failed' || st === 'disconnected') {
      playing.value = false
      if (!noticeMsg.value) {
        previewError.value = new ApiError(0, 'PLAYBACK_DISCONNECTED', '')
        errorMsg.value = '画面连接中断，请点击「重连」。'
      }
    }
  }

  const offer = await peer.createOffer()
  await peer.setLocalDescription(offer)
  await waitIceGathering(peer)
  if (connectSeq !== seq || activePeer !== peer) return

  const sdp = peer.localDescription?.sdp || offer.sdp || ''
  const answer = await requestJson<WebRtcAnswerResponse>(
    `/node/api/runs/${encodeURIComponent(runId)}/preview/webrtc/`,
    {
      method: 'POST',
      body: { sdp, kind: kind.value, viewerId: viewerId.value },
    },
  )
  if (connectSeq !== seq || activePeer !== peer) return
  await peer.setRemoteDescription(answer)
}

async function acquireAndPlay(): Promise<void> {
  const tgt = props.target
  if (!props.visible || !tgt?.runId) return

  const seq = ++connectSeq
  clearRenewTimer()
  closePeer()
  connecting.value = true
  errorMsg.value = ''
  noticeMsg.value = ''
  previewError.value = null

  const genVid =
    viewerId.value ?? `v-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`
  try {
    const res = await requestJson<PreviewLeaseResponse>(
      `/node/api/runs/${encodeURIComponent(tgt.runId)}/preview/lease/`,
      {
        method: 'POST',
        body: { viewerId: genVid, ttlSeconds: 30 },
      },
    )
    if (!props.visible || connectSeq !== seq) return

    activeRunId = tgt.runId
    viewerId.value = res.viewerId
    leaseMode.value = res.mode
    rawEnabled.value = Boolean(res.rawEnabled)
    activeViewers.value = res.activeViewers
    if (!canViewRaw.value) {
      kind.value = 'annotated'
    }

    renewTimer = window.setInterval(() => {
      void renewLease()
    }, 15000)

    await negotiateWebRtc(tgt.runId, seq)
  } catch (err) {
    if (connectSeq !== seq) return
    closePeer()
    previewError.value = err
    if (err instanceof ApiError && err.status === 409) {
      clearRenewTimer()
      noticeMsg.value = errorText(err, '当前无法预览，请查看任务状态。')
    } else {
      errorMsg.value = errorText(err, '暂时无法打开画面，请稍后点击「重连」。')
    }
  } finally {
    if (connectSeq === seq) {
      connecting.value = false
    }
  }
}

async function renewLease(): Promise<void> {
  if (!props.visible || !activeRunId || !viewerId.value) return
  const seq = connectSeq
  try {
    const res = await requestJson<PreviewLeaseResponse>(
      `/node/api/runs/${encodeURIComponent(activeRunId)}/preview/lease/`,
      {
        method: 'POST',
        body: { viewerId: viewerId.value, ttlSeconds: 30 },
      },
    )
    if (seq === connectSeq) activeViewers.value = res.activeViewers
  } catch (err) {
    if (seq !== connectSeq) return
    clearRenewTimer()
    previewError.value = err
    if (err instanceof ApiError && err.status === 409) {
      closePeer()
      activeRunId = null
      viewerId.value = null
      noticeMsg.value = errorText(err, '预览已结束，请查看任务状态。')
      errorMsg.value = ''
    } else {
      errorMsg.value = errorText(err, '无法保持画面连接，请点击「重连」。')
    }
  }
}

function handleVideoPlaying(): void {
  playing.value = true
  errorMsg.value = ''
  if (videoRef.value && videoRef.value.videoWidth > 0) {
    resolutionText.value = `${videoRef.value.videoWidth}×${videoRef.value.videoHeight}`
  }
}

function handleClose(): void {
  connectSeq += 1
  void releaseLease()
  emit('update:visible', false)
}

watch(
  () => kind.value,
  () => {
    if (!props.visible || !activeRunId || !viewerId.value) return
    const seq = ++connectSeq
    connecting.value = true
    errorMsg.value = ''
    void negotiateWebRtc(activeRunId, seq)
      .catch((err) => {
        if (connectSeq !== seq) return
        previewError.value = err
        errorMsg.value = errorText(err, '切换画面失败，请点击「重连」。')
      })
      .finally(() => {
        if (connectSeq === seq) connecting.value = false
      })
  },
)

watch(
  () => [props.visible, props.target?.runId] as const,
  ([open, runId], prev) => {
    const [prevOpen, prevRunId] = prev ?? [false, undefined]
    if (open && runId) {
      if (prevRunId && prevRunId !== runId) {
        void releaseLease()
      }
      kind.value = 'annotated'
      void acquireAndPlay()
    } else if (!open && prevOpen) {
      connectSeq += 1
      void releaseLease()
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  connectSeq += 1
  void releaseLease()
})
</script>

<template>
  <ElDialog
    :model-value="visible"
    width="min(1120px, 94vw)"
    top="4vh"
    destroy-on-close
    append-to-body
    @close="handleClose"
  >
    <template #header>
      <div class="preview-header">
        <div class="preview-header__title">
          <span class="preview-name">{{ target?.name ?? '实时预览' }}</span>
          <ElTag size="small" :type="target?.origin === 'LOCAL' ? 'success' : 'info'" effect="plain">
            {{ target?.origin === 'LOCAL' ? '本地' : '平台' }}
          </ElTag>
          <ElTag size="small" type="primary" effect="light">
            {{ leaseMode === 'ALWAYS' ? '常开' : '按需' }}
          </ElTag>
          <span v-if="resolutionText" class="preview-meta sf-mono">{{ resolutionText }}</span>
          <span v-if="activeViewers !== null" class="preview-meta">
            观看端 {{ activeViewers }}
          </span>
        </div>

        <div class="preview-header__actions">
          <ElRadioGroup v-if="canViewRaw" v-model="kind" size="small">
            <ElRadioButton value="annotated">检测画面</ElRadioButton>
            <ElRadioButton value="raw">原始画面</ElRadioButton>
          </ElRadioGroup>
          <ElButton size="small" :icon="Refresh" :loading="connecting" @click="acquireAndPlay">
            重连
          </ElButton>
        </div>
      </div>
    </template>

    <div class="preview-body">
      <ElAlert v-if="noticeMsg" :title="noticeMsg" type="info" show-icon :closable="false" />
      <ElAlert v-if="errorMsg" :title="errorMsg" type="error" show-icon :closable="false" />
      <ErrorDetails v-if="noticeMsg || errorMsg" :error="previewError" :subject="`预览任务 ${target?.taskId ?? ''}`" />

      <div class="preview-stage">
        <video
          ref="videoRef"
          autoplay
          playsinline
          muted
          controls
          class="preview-video"
          @playing="handleVideoPlaying"
        />
        <div v-if="!playing && !errorMsg && !noticeMsg" class="preview-waiting">
          {{ connecting ? '正在连接视频…' : '正在等待画面…' }}
        </div>
      </div>

      <details v-if="target?.runId" class="preview-footer">
        <summary>播放信息</summary>
        <span class="sf-mono">运行编号 {{ target.runId }}</span>
      </details>
    </div>
  </ElDialog>
</template>

<style scoped>
.preview-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding-right: 24px;
}

.preview-header__title,
.preview-header__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.preview-name {
  font-size: 15px;
  font-weight: 600;
  color: var(--sf-text-primary);
}

.preview-meta {
  font-size: 12px;
  color: var(--sf-text-secondary);
}

.preview-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.preview-stage {
  position: relative;
  width: 100%;
  aspect-ratio: 16 / 9;
  max-height: 74vh;
  background: #0f172a;
  border-radius: 10px;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
}

.preview-video {
  width: 100%;
  height: 100%;
  object-fit: contain;
  display: block;
}

.preview-waiting {
  position: absolute;
  padding: 8px 16px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.82);
  color: #e2e8f0;
  font-size: 13px;
  pointer-events: none;
}

.preview-footer {
  cursor: pointer;
  font-size: 13px;
  color: var(--sf-text-secondary);
}
</style>

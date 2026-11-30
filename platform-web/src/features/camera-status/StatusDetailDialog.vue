<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { ElButton, ElDialog, ElIcon, ElOption, ElSelect, vLoading } from 'element-plus'
import { VideoCamera } from '@element-plus/icons-vue'
import { getCamera, getChannelsForDevice } from '../../api/camera/api'
import type { DeviceChannel, CameraProfile } from '../../api/camera/types'
import { getCameraStatus } from '../../api/camera-status/api'
import type { StatusChannel, StatusLayer } from '../../api/camera-status/types'
import RequestError from '../../components/feedback/RequestError.vue'
import { usePageScope } from '../../composables/usePageScope'
import { sessionState } from '../../session/state'
import { addressLabel, addressText } from '../camera/address'
import { streamLabel } from '../camera/streamLabels'
import StatusPanel from './StatusPanel.vue'

const open = defineModel<boolean>({ required: true })

defineProps<{
  layer: StatusLayer
}>()

const target = shallowRef<{ channel: StatusChannel; profileId: string } | null>(null)
const selectedChannelId = ref<string | null>(null)
const selectedProfileId = ref<string | null>(null)
const channelOptions = ref<DeviceChannel[]>([])
const channelPage = ref(0)
const channelTotal = ref(0)
const channelLoading = ref(false)
const channelError = shallowRef<unknown>(null)
const detailLoading = ref(false)
const diagnosticTarget = shallowRef<{
  cameraId: string
  name: string
  profiles: CameraProfile[]
} | null>(null)
const deviceModel = ref<string | null>(null)
const deviceError = ref<unknown>(null)
const captureScope = usePageScope()

watch(
  () => sessionState.epoch,
  () => {
    open.value = false
    target.value = null
    selectedChannelId.value = null
    selectedProfileId.value = null
  },
  { flush: 'sync' },
)

watch(
  () => (open.value ? selectedChannelId.value : null),
  async (cameraId, _previous, onCleanup) => {
    deviceModel.value = null
    deviceError.value = null
    diagnosticTarget.value = null
    detailLoading.value = false
    if (!cameraId) return
    const inScope = captureScope()
    const controller = new globalThis.AbortController()
    onCleanup(() => controller.abort())
    detailLoading.value = true
    try {
      const [camera, status] = await Promise.all([
        getCamera(cameraId, controller.signal),
        getCameraStatus(cameraId, controller.signal),
      ])
      if (controller.signal.aborted || !inScope()) return
      const model = camera.deviceSummary?.model
      deviceModel.value = typeof model === 'string' && model.trim() ? model.trim() : null
      const byId = new Map(camera.profiles.map((profile) => [profile.streamProfileId, profile]))
      const profiles = status.profiles.flatMap((profile) => {
        const detail = byId.get(profile.streamProfileId)
        return detail?.enabled ? [detail] : []
      })
      diagnosticTarget.value = { cameraId, name: camera.name, profiles }
      selectedProfileId.value =
        cameraId === target.value?.channel.channelId &&
        profiles.some((profile) => profile.streamProfileId === target.value?.profileId)
          ? target.value.profileId
          : (profiles[0]?.streamProfileId ?? null)
    } catch (cause) {
      if (!controller.signal.aborted && inScope()) deviceError.value = cause
    } finally {
      if (!controller.signal.aborted && inScope()) detailLoading.value = false
    }
  },
  { flush: 'sync' },
)

let channelRevision = 0
watch(
  () => (open.value ? target.value?.channel.deviceId : null),
  (deviceId) => {
    ++channelRevision
    channelOptions.value = []
    channelPage.value = 0
    channelTotal.value = 0
    channelError.value = null
    channelLoading.value = false
    if (deviceId) void loadChannels()
  },
  { flush: 'sync' },
)

async function loadChannels(): Promise<void> {
  const deviceId = target.value?.channel.deviceId
  if (!open.value || !deviceId || channelLoading.value) return
  const revision = channelRevision
  const inScope = captureScope()
  channelLoading.value = true
  channelError.value = null
  try {
    const result = await getChannelsForDevice(deviceId, { page: channelPage.value + 1, size: 50 })
    if (revision !== channelRevision || !open.value || !inScope()) return
    const known = new Map(channelOptions.value.map((camera) => [camera.channelId, camera]))
    for (const camera of result.items) known.set(camera.channelId, camera)
    channelOptions.value = [...known.values()]
    channelPage.value = result.page
    channelTotal.value = result.total
  } catch (cause) {
    if (revision === channelRevision && inScope()) channelError.value = cause
  } finally {
    if (revision === channelRevision && inScope()) channelLoading.value = false
  }
}

function selectTarget(channel: StatusChannel, profileId: string): void {
  target.value = { channel, profileId }
  selectedChannelId.value = channel.channelId
  selectedProfileId.value = profileId
  open.value = true
}

defineExpose({ selectTarget })

function profileOptionLabel(profile: CameraProfile): string {
  const title = streamLabel(profile, diagnosticTarget.value?.profiles, diagnosticTarget.value?.name)
  if (profile.width && profile.height) {
    return `${title} (${profile.width}×${profile.height})`
  }
  return title
}
</script>

<template>
  <ElDialog
    v-model="open"
    title="状态详情"
    width="680px"
    align-center
    append-to-body
    class="management-dialog status-detail-dialog"
    :destroy-on-close="false"
  >
    <template v-if="target">
      <RequestError :error="deviceError" advice="请重新打开状态详情以读取相机档案。" />
      <div v-loading="detailLoading">
        <StatusPanel
          :camera="diagnosticTarget"
          :initial-profile-id="selectedProfileId"
          :initial-layer="layer"
          :show-profile-selector="false"
          :active="open"
        >
          <template #summary="{ connection }">
            <section class="status-device-summary" aria-label="设备档案摘要">
              <div class="device-summary-heading">
                <div class="device-summary-icon-wrap" aria-hidden="true">
                  <ElIcon class="device-summary-icon"><VideoCamera /></ElIcon>
                </div>
                <div class="device-summary-title">
                  <h3 :title="target.channel.deviceName || target.channel.name">
                    {{ target.channel.deviceName || target.channel.name }}
                  </h3>
                  <div class="device-summary-meta">
                    <span
                      :title="`${addressLabel(target.channel.accessAddress)}：${addressText(target.channel.accessAddress)}`"
                      >{{ addressLabel(target.channel.accessAddress) }}：{{
                        addressText(target.channel.accessAddress)
                      }}</span
                    >
                    <span :title="`型号：${deviceModel || '未获取'}`"
                      >型号：{{ deviceModel || '未获取' }}</span
                    >
                  </div>
                </div>
                <span
                  class="device-connection"
                  :class="`state-${target.channel.lifecycle === 'ENABLED' ? connection.state : 'disabled'}`"
                  :title="connection.title"
                >
                  <i aria-hidden="true" />{{
                    target.channel.lifecycle === 'DISABLED'
                      ? '已停用'
                      : target.channel.lifecycle === 'PENDING_ASSIGNMENT'
                        ? '待归档'
                        : connection.label
                  }}
                </span>
              </div>
              <div
                v-if="channelTotal > 1 || (diagnosticTarget?.profiles.length ?? 0) > 1"
                class="detection-target-options"
              >
                <span class="detection-target-label">检测目标</span>
                <div class="detection-target-controls">
                  <ElSelect
                    v-if="channelTotal > 1"
                    v-model="selectedChannelId"
                    filterable
                    aria-label="检测通道"
                    placeholder="选择检测通道"
                    :loading="channelLoading"
                  >
                    <ElOption
                      v-for="camera in channelOptions"
                      :key="camera.channelId"
                      :value="camera.channelId"
                      :label="camera.name"
                      :disabled="camera.lifecycle !== 'ENABLED'"
                    />
                  </ElSelect>
                  <ElSelect
                    v-if="(diagnosticTarget?.profiles.length ?? 0) > 1"
                    v-model="selectedProfileId"
                    aria-label="检测码流"
                    placeholder="选择检测码流"
                  >
                    <ElOption
                      v-for="profile in diagnosticTarget?.profiles"
                      :key="profile.streamProfileId"
                      :value="profile.streamProfileId"
                      :label="profileOptionLabel(profile)"
                    />
                  </ElSelect>
                  <ElButton
                    v-if="channelOptions.length < channelTotal"
                    :loading="channelLoading"
                    @click="loadChannels"
                    >加载更多</ElButton
                  >
                </div>
              </div>
            </section>
            <RequestError :error="channelError" advice="可重新打开状态详情以加载通道选项。" />
          </template>
        </StatusPanel>
      </div>
    </template>
  </ElDialog>
</template>

<style>
.el-dialog.management-dialog.status-detail-dialog {
  width: min(680px, calc(100vw - 32px));
  max-height: calc(100dvh - 64px);
  margin: auto;
  border-radius: 12px;
  overflow: hidden;
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.14);
}
.status-detail-dialog > .el-dialog__header {
  padding: 16px 48px 16px 22px;
}
.status-detail-dialog .el-dialog__title {
  font-size: 16px;
  font-weight: 600;
  color: #0f172a;
}
.status-detail-dialog > .el-dialog__body {
  padding: 18px 22px 20px;
}
</style>

<style scoped>
.status-device-summary {
  padding: 16px;
  margin-bottom: 16px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
}
.device-summary-heading {
  display: flex;
  align-items: flex-start;
  gap: 12px;
}
.device-summary-icon-wrap {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  border-radius: 10px;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  flex-shrink: 0;
}
.device-summary-icon {
  font-size: 20px;
}
.device-summary-title {
  flex: 1;
  min-width: 0;
}
.device-summary-title h3 {
  margin: 0;
  overflow: hidden;
  color: #0f172a;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.device-connection {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border: 1px solid #e2e8f0;
  border-radius: 99px;
  background: #fff;
  color: #64748b;
  font-size: 12px;
  font-weight: 600;
}
.device-connection.state-accessible {
  border-color: #a7f3d0;
  background: #ecfdf5;
  color: #059669;
}
.device-connection.state-failed {
  border-color: #fecaca;
  background: #fef2f2;
  color: #b91c1c;
}
.device-connection i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.device-summary-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
  margin-top: 6px;
  color: #64748b;
  font-size: 12px;
  line-height: 1.5;
  font-variant-numeric: tabular-nums;
}
.device-summary-meta > span {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.device-summary-meta > span + span {
  padding-left: 12px;
  border-left: 1px solid #cbd5e1;
}
.detection-target-options {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px 14px;
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px solid #e2e8f0;
  color: #334155;
  font-size: 13px;
}
.detection-target-label {
  color: #475569;
  font-weight: 600;
  flex-shrink: 0;
}
.detection-target-controls {
  display: flex;
  flex-wrap: wrap;
  flex: 1;
  gap: 10px;
  min-width: 0;
}
.detection-target-controls :deep(.el-select) {
  flex: 1 1 180px;
  min-width: 0;
}
</style>
